package main

import (
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"sync"
	"syscall"
	"time"
)

// proc keeps one RustDesk server program running, restarting it if it exits.
type proc struct {
	name    string
	bin     string
	dir     string
	args    func() []string
	logFile *rotatingFile

	mu       sync.Mutex
	cmd      *exec.Cmd
	running  bool
	restarts int
	lastExit string
	stopping bool
	planned  bool // restart() was asked for: not a crash
	done     chan struct{}
}

func newProc(name, bin, dir string, args func() []string) *proc {
	return &proc{
		name:    name,
		bin:     bin,
		dir:     dir,
		args:    args,
		logFile: &rotatingFile{path: filepath.Join(dir, name+".log"), max: 2 << 20},
		done:    make(chan struct{}),
	}
}

func (p *proc) start() { go p.loop() }

func (p *proc) loop() {
	defer close(p.done)
	backoff := 2 * time.Second
	for {
		p.mu.Lock()
		if p.stopping {
			p.mu.Unlock()
			return
		}
		cmd := exec.Command(p.bin, p.args()...)
		cmd.Dir = p.dir
		cmd.Stdout = p.logFile
		cmd.Stderr = p.logFile
		cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
		err := cmd.Start()
		if err == nil {
			p.cmd = cmd
			p.running = true
		}
		p.mu.Unlock()

		started := time.Now()
		if err == nil {
			fmt.Fprintf(p.logFile, "--- %s started: %s %v\n", time.Now().Format(time.RFC3339), p.name, cmd.Args[1:])
			err = cmd.Wait()
		}

		p.mu.Lock()
		p.running = false
		p.cmd = nil
		if err != nil {
			p.lastExit = err.Error()
		} else {
			p.lastExit = "exited"
		}
		stopping := p.stopping
		if !stopping && !p.planned {
			p.restarts++
		}
		planned := p.planned
		p.planned = false
		p.mu.Unlock()
		if stopping {
			return
		}
		fmt.Fprintf(p.logFile, "--- %s stopped (%v), restarting\n", p.name, err)
		if planned {
			backoff = 2 * time.Second
			time.Sleep(500 * time.Millisecond)
			continue
		}
		if time.Since(started) > time.Minute {
			backoff = 2 * time.Second // it ran fine for a while: restart quickly
		}
		time.Sleep(backoff)
		if backoff < time.Minute {
			backoff *= 2
		}
	}
}

// restart stops the running program; the loop starts it again with fresh args.
func (p *proc) restart() {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.cmd != nil && p.cmd.Process != nil {
		p.planned = true
		_ = syscall.Kill(-p.cmd.Process.Pid, syscall.SIGTERM)
	}
}

// stop ends the program for good and waits up to 10 s for it to exit.
func (p *proc) stop() {
	p.mu.Lock()
	p.stopping = true
	var pid int
	if p.cmd != nil && p.cmd.Process != nil {
		pid = p.cmd.Process.Pid
		_ = syscall.Kill(-pid, syscall.SIGTERM)
	}
	p.mu.Unlock()
	select {
	case <-p.done:
	case <-time.After(10 * time.Second):
		if pid > 0 {
			_ = syscall.Kill(-pid, syscall.SIGKILL)
		}
	}
}

func (p *proc) state() (running bool, restarts int, lastExit string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.running, p.restarts, p.lastExit
}

// rotatingFile is an append-only log that keeps one old copy once it passes max bytes.
type rotatingFile struct {
	path string
	max  int64
	mu   sync.Mutex
}

var _ io.Writer = (*rotatingFile)(nil)

func (r *rotatingFile) Write(b []byte) (int, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if st, err := os.Stat(r.path); err == nil && st.Size()+int64(len(b)) > r.max {
		_ = os.Rename(r.path, r.path+".1")
	}
	f, err := os.OpenFile(r.path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o644)
	if err != nil {
		return len(b), nil // never let logging stop the server
	}
	defer f.Close()
	return f.Write(b)
}

// tail returns up to n bytes from the end of the log.
func (r *rotatingFile) tail(n int64) string {
	r.mu.Lock()
	defer r.mu.Unlock()
	f, err := os.Open(r.path)
	if err != nil {
		return ""
	}
	defer f.Close()
	st, _ := f.Stat()
	off := st.Size() - n
	if off < 0 {
		off = 0
	}
	buf := make([]byte, st.Size()-off)
	_, _ = f.ReadAt(buf, off)
	return string(buf)
}

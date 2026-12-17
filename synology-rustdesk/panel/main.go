// rdpanel runs the RustDesk server (hbbs + hbbr) on a Synology NAS and serves
// a small setup page on port 21120 for the person who installed it.
package main

import (
	"context"
	_ "embed"
	"encoding/base64"
	"encoding/json"
	"flag"
	"fmt"
	"html/template"
	"io"
	"log"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"syscall"
	"time"

	qrcode "github.com/skip2/go-qrcode"
)

const (
	clientVersion = "1.5.5"
	windowsURL    = "https://github.com/rustdesk/rustdesk/releases/download/" + clientVersion + "/rustdesk-" + clientVersion + "-x86_64.exe"
	androidURL    = "https://github.com/rustdesk/rustdesk/releases/download/" + clientVersion + "/rustdesk-" + clientVersion + "-universal-signed.apk"
)

//go:embed page.html
var pageHTML string

var hostnameRE = regexp.MustCompile(`^[A-Za-z0-9]([A-Za-z0-9-]{0,62}\.)*[A-Za-z0-9-]{1,63}$`)

type server struct {
	binDir  string
	dataDir string
	hbbs    *proc
	hbbr    *proc
	page    *template.Template

	mu       sync.Mutex
	hostname string

	dlMu sync.Mutex // one Windows download into the cache at a time
}

func main() {
	binDir := flag.String("bin", "", "folder with hbbs and hbbr")
	dataDir := flag.String("data", "", "folder for keys, database and logs")
	listen := flag.String("listen", ":21120", "address for the setup page")
	flag.Parse()
	if *binDir == "" || *dataDir == "" {
		log.Fatal("usage: rdpanel -bin DIR -data DIR")
	}
	s := newServer(*binDir, *dataDir)
	s.startServers()

	srv := &http.Server{Addr: *listen, Handler: s.routes(), ReadHeaderTimeout: 10 * time.Second}
	go func() {
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Printf("setup page: %v", err)
		}
	}()
	log.Printf("RustDesk server started; setup page on %s", *listen)

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGTERM, syscall.SIGINT)
	<-sig
	log.Print("stopping")
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	_ = srv.Shutdown(ctx)
	s.hbbr.stop()
	s.hbbs.stop()
}

func newServer(binDir, dataDir string) *server {
	_ = os.MkdirAll(filepath.Join(dataDir, "cache"), 0o755)
	s := &server{binDir: binDir, dataDir: dataDir, page: template.Must(template.New("page").Parse(pageHTML))}
	if b, err := os.ReadFile(filepath.Join(dataDir, "hostname")); err == nil {
		h := strings.TrimSpace(string(b))
		if hostnameRE.MatchString(h) {
			s.hostname = strings.ToLower(h)
		}
	}
	// -k _ : only apps that know this server's key may use it.
	s.hbbs = newProc("hbbs", filepath.Join(binDir, "hbbs"), dataDir, func() []string {
		args := []string{"-k", "_"}
		if h := s.getHostname(); h != "" {
			args = append(args, "-r", h+":21117")
		}
		return args
	})
	s.hbbr = newProc("hbbr", filepath.Join(binDir, "hbbr"), dataDir, func() []string { return []string{"-k", "_"} })
	return s
}

func (s *server) startServers() {
	s.hbbs.start()
	// hbbs creates the key pair on first start; hbbr must use the same one.
	for i := 0; i < 50 && s.publicKey() == ""; i++ {
		time.Sleep(200 * time.Millisecond)
	}
	s.hbbr.start()
}

func (s *server) getHostname() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.hostname
}

func (s *server) setHostname(h string) error {
	h = strings.ToLower(strings.TrimSpace(h))
	h = strings.TrimPrefix(strings.TrimPrefix(h, "https://"), "http://")
	h = strings.TrimSuffix(h, "/")
	if !hostnameRE.MatchString(h) {
		return fmt.Errorf("%q doesn't look like an address such as myhome.synology.me", h)
	}
	if err := os.WriteFile(filepath.Join(s.dataDir, "hostname"), []byte(h+"\n"), 0o644); err != nil {
		return err
	}
	s.mu.Lock()
	s.hostname = h
	s.mu.Unlock()
	s.hbbs.restart() // picks up the new relay address
	return nil
}

func (s *server) publicKey() string {
	b, err := os.ReadFile(filepath.Join(s.dataDir, "id_ed25519.pub"))
	if err != nil {
		return ""
	}
	return strings.TrimSpace(string(b))
}

// configString is what RustDesk's mobile app reads from a QR code:
// "config=" + reversed base64url of {"host","relay","api","key"}.
func configString(host, key string) string {
	j, _ := json.Marshal(map[string]string{"host": host, "relay": "", "api": "", "key": key})
	enc := []rune(base64.URLEncoding.EncodeToString(j))
	for i, k := 0, len(enc)-1; i < k; i, k = i+1, k-1 {
		enc[i], enc[k] = enc[k], enc[i]
	}
	return "config=" + string(enc)
}

// windowsFileName makes the Windows app set itself up for this server.
// The trailing comma keeps it working if Windows renames a second download to "... (1).exe".
func windowsFileName(host, key string) string {
	return "rustdesk-host=" + host + ",key=" + key + ",.exe"
}

// ------------------------------------------------------------------ web

func (s *server) routes() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("/", s.handlePage)
	m.HandleFunc("/hostname", s.lanOnly(s.handleHostname))
	m.HandleFunc("/status.json", s.handleStatus)
	m.HandleFunc("/qr/config.png", s.handleConfigQR)
	m.HandleFunc("/qr/android.png", func(w http.ResponseWriter, r *http.Request) { writeQR(w, androidURL) })
	m.HandleFunc("/download/windows", s.lanOnly(s.handleWindows))
	m.HandleFunc("/logs", s.lanOnly(s.handleLogs))
	return m
}

// lanOnly refuses anything not coming from the home network (the page port
// isn't meant to be forwarded on the router, but this makes sure).
func (s *server) lanOnly(h http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		host, _, _ := net.SplitHostPort(r.RemoteAddr)
		a, err := netip.ParseAddr(host)
		if err != nil || !(a.IsLoopback() || a.IsPrivate() || a.IsLinkLocalUnicast()) {
			http.Error(w, "only available from your home network", http.StatusForbidden)
			return
		}
		h(w, r)
	}
}

type status struct {
	Hostname     string   `json:"hostname"`
	Key          string   `json:"key"`
	HbbsRunning  bool     `json:"hbbs_running"`
	HbbrRunning  bool     `json:"hbbr_running"`
	IDPortOpen   bool     `json:"id_port_open"`
	RelayPortOK  bool     `json:"relay_port_open"`
	Restarts     int      `json:"restarts"`
	ResolvesTo   []string `json:"resolves_to"`
	ResolveError string   `json:"resolve_error,omitempty"`
	LanIPs       []string `json:"lan_ips"`
	AllGood      bool     `json:"all_good"`
}

func (s *server) status() status {
	st := status{Hostname: s.getHostname(), Key: s.publicKey(), LanIPs: lanIPs()}
	var r1, r2 int
	st.HbbsRunning, r1, _ = s.hbbs.state()
	st.HbbrRunning, r2, _ = s.hbbr.state()
	st.Restarts = r1 + r2
	st.IDPortOpen = portOpen("127.0.0.1:21116")
	st.RelayPortOK = portOpen("127.0.0.1:21117")
	if st.Hostname != "" {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		addrs, err := net.DefaultResolver.LookupHost(ctx, st.Hostname)
		if err != nil {
			st.ResolveError = "This address can't be found yet. Check it's spelled right and that DDNS is set up."
		}
		st.ResolvesTo = addrs
	}
	st.AllGood = st.HbbsRunning && st.HbbrRunning && st.IDPortOpen && st.RelayPortOK &&
		st.Hostname != "" && st.ResolveError == "" && st.Key != ""
	return st
}

func (s *server) handlePage(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/" {
		http.NotFound(w, r)
		return
	}
	st := s.status()
	data := struct {
		status
		ClientVersion string
		WindowsName   string
		AndroidURL    string
		Error         string
		Saved         bool
	}{st, clientVersion, "", androidURL, r.URL.Query().Get("error"), r.URL.Query().Has("saved")}
	if st.Hostname != "" && st.Key != "" {
		data.WindowsName = windowsFileName(st.Hostname, st.Key)
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	if err := s.page.Execute(w, data); err != nil {
		log.Printf("page: %v", err)
	}
}

func (s *server) handleHostname(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Redirect(w, r, "/", http.StatusSeeOther)
		return
	}
	if err := s.setHostname(r.FormValue("hostname")); err != nil {
		http.Redirect(w, r, "/?error="+template.URLQueryEscaper(err.Error()), http.StatusSeeOther)
		return
	}
	http.Redirect(w, r, "/?saved", http.StatusSeeOther)
}

func (s *server) handleStatus(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(s.status())
}

func (s *server) handleConfigQR(w http.ResponseWriter, r *http.Request) {
	h, k := s.getHostname(), s.publicKey()
	if h == "" || k == "" {
		http.Error(w, "server address not set yet", http.StatusNotFound)
		return
	}
	writeQR(w, configString(h, k))
}

func writeQR(w http.ResponseWriter, text string) {
	png, err := qrcode.Encode(text, qrcode.Medium, 320)
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(png)
}

// handleWindows downloads the official RustDesk installer once, then hands it
// out under a file name that carries this server's address and key.
func (s *server) handleWindows(w http.ResponseWriter, r *http.Request) {
	h, k := s.getHostname(), s.publicKey()
	if h == "" || k == "" {
		http.Error(w, "Set your server address on the setup page first.", http.StatusConflict)
		return
	}
	path, err := s.cachedWindowsInstaller()
	if err != nil {
		http.Error(w, "Couldn't download RustDesk from GitHub: "+err.Error(), http.StatusBadGateway)
		return
	}
	f, err := os.Open(path)
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	defer f.Close()
	st, _ := f.Stat()
	w.Header().Set("Content-Type", "application/vnd.microsoft.portable-executable")
	w.Header().Set("Content-Disposition", `attachment; filename="`+windowsFileName(h, k)+`"`)
	http.ServeContent(w, r, "", st.ModTime(), f)
}

func (s *server) cachedWindowsInstaller() (string, error) {
	s.dlMu.Lock()
	defer s.dlMu.Unlock()
	path := filepath.Join(s.dataDir, "cache", "rustdesk-"+clientVersion+"-x86_64.exe")
	if st, err := os.Stat(path); err == nil && st.Size() > 1<<20 {
		return path, nil
	}
	client := &http.Client{Timeout: 10 * time.Minute}
	resp, err := client.Get(windowsURL)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return "", fmt.Errorf("GitHub answered %s", resp.Status)
	}
	tmp := path + ".part"
	out, err := os.Create(tmp)
	if err != nil {
		return "", err
	}
	n, err := io.Copy(out, resp.Body)
	out.Close()
	if err != nil || n < 1<<20 {
		os.Remove(tmp)
		if err == nil {
			err = fmt.Errorf("download too small (%d bytes)", n)
		}
		return "", err
	}
	return path, os.Rename(tmp, path)
}

func (s *server) handleLogs(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	fmt.Fprintf(w, "==== hbbs (ID server) ====\n%s\n\n==== hbbr (relay) ====\n%s\n",
		s.hbbs.logFile.tail(20000), s.hbbr.logFile.tail(20000))
}

func portOpen(addr string) bool {
	c, err := net.DialTimeout("tcp", addr, time.Second)
	if err != nil {
		return false
	}
	c.Close()
	return true
}

// lanIPs lists the NAS's home-network addresses (for the router setup step).
func lanIPs() []string {
	var out []string
	ifaces, _ := net.Interfaces()
	for _, ifc := range ifaces {
		if ifc.Flags&net.FlagUp == 0 || ifc.Flags&net.FlagLoopback != 0 ||
			strings.HasPrefix(ifc.Name, "docker") || strings.HasPrefix(ifc.Name, "veth") {
			continue
		}
		addrs, _ := ifc.Addrs()
		for _, a := range addrs {
			if n, ok := a.(*net.IPNet); ok {
				if ip, ok := netip.AddrFromSlice(n.IP); ok && ip.Unmap().Is4() && ip.IsPrivate() {
					out = append(out, ip.Unmap().String())
				}
			}
		}
	}
	return out
}

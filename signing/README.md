`private-dns.keystore` is a standard Android debug keystore (passwords `android`, alias
`androiddebugkey`). It signs every build of the Private DNS app, so new versions install over
old ones. It protects nothing secret: it only proves an update came from the same build setup.

// Command nod-door stands between the phone and Nod. Nod's token stays on the server, and each phone
// gets a key of its own that works for the app's routes only and can be revoked by itself (GATE-13 in
// docs/app/rules.md).
//
//	nod-door serve            the service, see deploy/nod-door.service
//	nod-door list             the paired phones
//	nod-door revoke <id>      ends one phone's access, open streams within two seconds
//	nod-door app-version <code> <name>   the newest app, which the phones then mention
package main

import (
	"errors"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

var tokenForm = regexp.MustCompile(`^[A-Za-z0-9_-]{43,}$`)

func main() {
	log.SetFlags(0)
	state := flag.String("state", "/var/lib/nod-door", "the folder of the device file")
	listen := flag.String("listen", "127.0.0.1:4320", "the loopback address to listen on")
	nod := flag.String("nod", "127.0.0.1:4310", "Nod's address")
	nodHost := flag.String("nod-host", "", "the Host that Nod answers to")
	tokenFile := flag.String("token-file", "", "the file that holds Nod's token")
	flag.Parse()
	var err error
	switch s := newStore(*state); {
	case flag.Arg(0) == "serve" && flag.NArg() == 1:
		err = serve(s, *listen, *nod, *nodHost, *tokenFile)
	case flag.Arg(0) == "list" && flag.NArg() == 1:
		err = list(s)
	case flag.Arg(0) == "revoke" && flag.NArg() == 2:
		err = revoke(s, flag.Arg(1))
	case flag.Arg(0) == "app-version" && flag.NArg() == 3:
		err = setAppVersion(s, flag.Arg(1), flag.Arg(2))
	default:
		err = errors.New("use: nod-door [flags] serve | list | revoke <id> | app-version <code> <name>")
	}
	if err != nil {
		log.Fatal(err)
	}
}

func serve(s *store, listen, nod, nodHost, tokenFile string) error {
	addr, err := netip.ParseAddrPort(listen)
	if err != nil || !addr.Addr().IsLoopback() {
		return errors.New("-listen is not a loopback address with a port")
	}
	if nodHost == "" {
		return errors.New("-nod-host is needed")
	}
	token, err := readToken(tokenFile)
	if err != nil {
		return err
	}
	if _, err := s.devices(); err != nil {
		return fmt.Errorf("the device file: %w", err)
	}
	l, err := net.Listen("tcp", listen)
	if err != nil {
		return err
	}
	go func() {
		for range time.Tick(2 * time.Second) {
			s.closeRevoked()
		}
	}()
	server := &http.Server{
		Handler:           newDoor(s, &url.URL{Scheme: "http", Host: nod}, nodHost, token),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       2 * time.Minute,
		MaxHeaderBytes:    16 << 10,
	}
	log.Printf("listening on %s", listen)
	return server.Serve(l)
}

func readToken(path string) (string, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return "", err
	}
	token := strings.TrimSpace(string(raw))
	if !tokenForm.MatchString(token) {
		return "", fmt.Errorf("%s does not hold a token of Nod", filepath.Base(path))
	}
	return token, nil
}

func list(s *store) error {
	devices, err := s.devices()
	for _, d := range devices {
		fmt.Printf("%s  %s  %s\n", d.ID, d.Added.Format(time.DateOnly), d.Name)
	}
	return err
}

func revoke(s *store, id string) error {
	found, err := s.remove(id)
	if err == nil && !found {
		err = fmt.Errorf("no phone has the id %q", id)
	}
	return err
}

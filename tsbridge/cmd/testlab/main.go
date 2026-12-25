// Command testlab runs internal/testlab as a program, for tests on emulators and phones.
//
// It prints one line of JSON once the gate answers:
//
//	{"controlURL", "gateHost", "gateStableID", "caPEM", "authKey", "appTag", "adminURL"}
//
// and then takes the lab's methods as POST requests on the admin port, with the
// arguments in the query:
//
//	/lab/complete-login?url=        /lab/add-peer?name=      /lab/remove-peers
//	/lab/inbound-rule?on=           /lab/maps-off?on=        /lab/sign-ins-off?on=
//	/lab/app-key-expiry?in=<1h>     /lab/move-gate           /lab/restart-gate?same=
//	/lab/lock-on                    /lab/sign-app            /lab/busy?registrations=
//	/lab/gate-shut?on=              /lab/gate-moving?on=
//
// GET /lab/hostinfo is what the app's node told about the phone, and GET /lab/registrations
// the number of sign-ins and sign-outs so far.
//
// The network has no secrets and nothing real in it. Whoever reaches the admin port
// controls it, so bind it to an address that only the test device reaches.
package main

import (
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"

	"nodandroid/tsbridge/internal/testlab"
)

func main() {
	var o testlab.Options
	flag.StringVar(&o.IP, "ip", "127.0.0.1", "address of all servers, as the test device reaches it")
	flag.IntVar(&o.ControlPort, "control-port", 0, "TCP port of the control server")
	flag.IntVar(&o.DERPPort, "derp-port", 0, "TCP port of the relay")
	flag.IntVar(&o.STUNPort, "stun-port", 0, "UDP port of the STUN server")
	adminPort := flag.Int("admin-port", 0, "TCP port of the admin server")
	flag.StringVar(&o.GateName, "gate-name", "gate", "the gate's host name")
	flag.BoolVar(&o.RequireLogin, "require-login", false, "nodes sign in through /lab/complete-login")
	flag.BoolVar(&o.IgnoreTags, "ignore-tags", false, "hand out no tags")
	flag.BoolVar(&o.DemandLogs, "demand-logs", false, "want the app's node to send its logs to Tailscale")
	verbose := flag.Bool("v", false, "log to stderr")
	flag.Parse()
	log.SetFlags(log.Ltime)
	if *verbose {
		o.Logf = log.Printf
	}
	if err := run(o, *adminPort); err != nil {
		log.Fatal(err)
	}
}

func run(o testlab.Options, adminPort int) error {
	lab, err := testlab.Start(o)
	if err != nil {
		return err
	}
	defer lab.Close()
	ln, err := net.Listen("tcp", net.JoinHostPort(o.IP, strconv.Itoa(adminPort)))
	if err != nil {
		return err
	}
	server := &http.Server{Handler: admin(lab)}
	go server.Serve(ln)
	defer server.Close()
	err = json.NewEncoder(os.Stdout).Encode(map[string]string{
		"controlURL":   lab.ControlURL(),
		"gateHost":     lab.GateHost(),
		"gateStableID": lab.GateStableID(),
		"caPEM":        string(lab.CAPEM()),
		"authKey":      testlab.AuthKey,
		"appTag":       testlab.AppTag,
		"adminURL":     "http://" + ln.Addr().String(),
	})
	if err != nil {
		return err
	}
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, os.Interrupt, syscall.SIGTERM)
	<-stop
	return nil
}

func admin(lab *testlab.Lab) http.Handler {
	mux := http.NewServeMux()
	do := func(name string, f func(*http.Request) error) {
		mux.HandleFunc("POST /lab/"+name, func(w http.ResponseWriter, r *http.Request) {
			if err := f(r); err != nil {
				http.Error(w, err.Error(), http.StatusBadRequest)
				return
			}
			fmt.Fprintln(w, "ok")
		})
	}
	toggle := func(name string, f func(bool)) {
		do(name, func(r *http.Request) error {
			on, err := strconv.ParseBool(r.URL.Query().Get("on"))
			if err == nil {
				f(on)
			}
			return err
		})
	}
	do("complete-login", func(r *http.Request) error {
		if !lab.CompleteLogin(r.URL.Query().Get("url")) {
			return errors.New("unknown URL")
		}
		return nil
	})
	do("add-peer", func(r *http.Request) error {
		name := r.URL.Query().Get("name")
		if name == "" {
			return errors.New("no name")
		}
		lab.AddPeer(name)
		return nil
	})
	do("remove-peers", func(*http.Request) error { lab.RemovePeers(); return nil })
	toggle("inbound-rule", lab.SetInboundRule)
	toggle("maps-off", lab.SetMapsOff)
	toggle("sign-ins-off", lab.SetSignInsOff)
	toggle("gate-shut", lab.SetGateShut)
	toggle("gate-moving", lab.SetGateMoving)
	do("busy", func(r *http.Request) error {
		registrations, err := strconv.Atoi(r.URL.Query().Get("registrations"))
		if err == nil {
			lab.SetBusy(registrations)
		}
		return err
	})
	do("app-key-expiry", func(r *http.Request) error {
		in, err := time.ParseDuration(r.URL.Query().Get("in"))
		if err != nil {
			return err
		}
		return lab.SetAppKeyExpiry(time.Now().Add(in))
	})
	do("move-gate", func(*http.Request) error { _, err := lab.MoveGate(); return err })
	do("restart-gate", func(r *http.Request) error {
		same, err := strconv.ParseBool(r.URL.Query().Get("same"))
		if err != nil {
			return err
		}
		return lab.RestartGate(same)
	})
	do("lock-on", func(r *http.Request) error { return lab.LockOn(r.Context()) })
	do("sign-app", func(r *http.Request) error { return lab.SignApp(r.Context()) })
	mux.HandleFunc("GET /lab/hostinfo", func(w http.ResponseWriter, r *http.Request) {
		json.NewEncoder(w).Encode(lab.AppHostinfo())
	})
	mux.HandleFunc("GET /lab/registrations", func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintln(w, len(lab.Registrations()))
	})
	return mux
}

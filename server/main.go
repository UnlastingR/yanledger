package main

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"errors"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"regexp"
	"strings"
	"syscall"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

var scopePattern = regexp.MustCompile("^[a-z0-9][a-z0-9_-]{0,47}$")

type ledgerCredential struct {
	name   string
	digest [32]byte
}

type credentialEntry struct {
	Name  string `json:"name"`
	Token string `json:"token"`
}

func main() {
	if err := run(); err != nil {
		log.Fatal(err)
	}
}

func run() error {
	data, err := readFile("YANLEDGER_CREDENTIALS_FILE", 16*1024)
	if err != nil {
		return err
	}
	credentials, err := loadCredentials(data)
	if err != nil {
		return err
	}
	passwordFile, err := readFile("YANLEDGER_DB_PASSWORD_FILE", 512)
	if err != nil {
		return err
	}
	password := strings.TrimRight(string(passwordFile), "\r\n")
	if len(password) < 20 || strings.ContainsAny(password, "\r\n\x00") {
		return errors.New("PostgreSQL password must have at least 20 characters and no embedded line breaks")
	}
	cert, err := tls.LoadX509KeyPair(os.Getenv("YANLEDGER_TLS_CERT_FILE"), os.Getenv("YANLEDGER_TLS_KEY_FILE"))
	if err != nil {
		return errors.New("a readable TLS certificate chain and private key are required")
	}
	conn := url.URL{
		Scheme: "postgres",
		User:   url.UserPassword(env("PGUSER", "yanledger"), password),
		Host:   net.JoinHostPort(env("PGHOST", "127.0.0.1"), env("PGPORT", "5432")),
		Path:   "/" + env("PGDATABASE", "yanledger"),
	}
	sslmode := env("PGSSLMODE", "verify-full")
	if sslmode != "verify-full" && sslmode != "disable" {
		return errors.New("PGSSLMODE must be verify-full or disable for a private database network")
	}
	connectionOptions := url.Values{"sslmode": {sslmode}}
	if root := os.Getenv("PGSSLROOTCERT"); root != "" {
		connectionOptions.Set("sslrootcert", root)
	}
	conn.RawQuery = connectionOptions.Encode()

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	startup, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	cfg, err := pgxpool.ParseConfig(conn.String())
	if err != nil {
		return errors.New("invalid PostgreSQL configuration")
	}
	cfg.MaxConns = 8
	pool, err := pgxpool.NewWithConfig(startup, cfg)
	if err != nil {
		return errors.New("could not open PostgreSQL pool")
	}
	defer pool.Close()
	db := store{pool: pool}
	if err := db.migrate(startup, credentials); err != nil {
		return errors.New("cannot initialize PostgreSQL; check connection, credentials and schema permissions")
	}

	srv := &http.Server{
		Addr:              env("YANLEDGER_LISTEN", "127.0.0.1:8787"),
		Handler:           handler(db, credentials),
		TLSConfig:         &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{cert}},
		ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second,
		WriteTimeout: 15 * time.Second, IdleTimeout: 45 * time.Second, MaxHeaderBytes: 8 * 1024,
	}
	listener, err := net.Listen("tcp", srv.Addr)
	if err != nil {
		return err
	}
	log.Printf("YanLedger HTTPS listening on %s", listener.Addr())
	stopped := make(chan struct{})
	go func() {
		defer close(stopped)
		<-ctx.Done()
		shutdown, done := context.WithTimeout(context.Background(), 8*time.Second)
		defer done()
		if err := srv.Shutdown(shutdown); err != nil {
			_ = srv.Close()
		}
	}()
	err = srv.ServeTLS(listener, "", "")
	stop()
	<-stopped
	if errors.Is(err, http.ErrServerClosed) {
		return nil
	}
	return err
}

func loadCredentials(body []byte) ([]ledgerCredential, error) {
	var entries []credentialEntry
	if !decodeJSON(body, &entries) || len(entries) < 1 || len(entries) > 64 {
		return nil, errors.New("credentials file must contain 1 to 64 named bearer records")
	}
	names := make(map[string]bool, len(entries))
	digests := make(map[[32]byte]bool, len(entries))
	credentials := make([]ledgerCredential, 0, len(entries))
	for _, entry := range entries {
		digest := sha256.Sum256([]byte(entry.Token))
		if !scopePattern.MatchString(entry.Name) || !tokenPattern.MatchString(entry.Token) ||
			names[entry.Name] || digests[digest] {
			return nil, errors.New("credentials require unique ledger names and unique 64-character lowercase hex tokens")
		}
		names[entry.Name], digests[digest] = true, true
		credentials = append(credentials, ledgerCredential{name: entry.Name, digest: digest})
	}
	return credentials, nil
}

func readFile(key string, limit int) ([]byte, error) {
	file, err := os.Open(os.Getenv(key))
	if err != nil {
		return nil, errors.New(key + " must point to a readable file")
	}
	defer file.Close()
	body, err := io.ReadAll(io.LimitReader(file, int64(limit)+1))
	if err != nil || len(body) < 1 || len(body) > limit {
		return nil, errors.New(key + " contains an invalid file")
	}
	return body, nil
}

func env(key, fallback string) string {
	if value := os.Getenv(key); value != "" {
		return value
	}
	return fallback
}

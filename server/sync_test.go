package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync"
	"testing"

	"github.com/jackc/pgx/v5/pgxpool"
)

var tokenA = strings.Repeat("1", 64)
var tokenB = strings.Repeat("2", 64)

func TestCredentialConfiguration(t *testing.T) {
	for _, body := range []string{
		`[]`, `[{"name":"home","token":"weak"}]`,
		fmt.Sprintf(`[{"name":"home","token":"%s"},{"name":"other","token":"%s"}]`, tokenA, tokenA),
		fmt.Sprintf(`[{"name":"home","token":"%s"},{"name":"home","token":"%s"}]`, tokenA, tokenB),
	} {
		if _, err := loadCredentials([]byte(body)); err == nil {
			t.Fatal("invalid credentials were accepted")
		}
	}
	credentials := fixtureCredentials(t)
	response := httptest.NewRecorder()
	handler(store{}, credentials).ServeHTTP(response, httptest.NewRequest("GET", "http://localhost/v1/changes", nil))
	if response.Code != http.StatusUpgradeRequired {
		t.Fatal("plain HTTP was accepted")
	}
}

func TestPostgresAccountIsolationReplayAndConflicts(t *testing.T) {
	server := newFixture(t)
	alice := server.pull(t, tokenA, "", 0, 20)
	bob := server.pull(t, tokenB, "", 0, 20)
	if alice.LedgerID == bob.LedgerID || alice.Cursor != 0 || bob.Cursor != 0 {
		t.Fatal("expected two distinct empty ledgers")
	}

	account := Operation{OpID: fixtureID(90), Record: Record{
		ID: fixtureID(50), Kind: "account", Account: &Account{Name: "模拟账户", Currency: "CNY"},
	}}
	initial := Operation{OpID: fixtureID(91), Record: sampleEntry(51, 2050)}
	initial.Record.Entry.AccountID = account.Record.ID
	result := server.push(t, tokenA, alice.LedgerID, account, initial)
	first := result[1].Change
	if result[0].Change == nil || first == nil || first.Revision != 2 {
		t.Fatalf("account and referenced entry were not accepted: %+v", result)
	}

	repeated := server.push(t, tokenA, alice.LedgerID, account, initial)
	if repeated[1].Change == nil || repeated[1].Change.Revision != first.Revision {
		t.Fatal("exact retry should return its original revision")
	}
	changedRetry := Operation{OpID: initial.OpID, Record: sampleEntry(51, 3000)}
	expectProblem(t, server.push(t, tokenA, alice.LedgerID, changedRetry)[0], "operation_reused")

	if got := server.pull(t, tokenB, bob.LedgerID, 0, 20); len(got.Changes) != 0 {
		t.Fatal("foreign records leaked")
	}
	code, _ := server.call(t, "GET", "/v1/changes", tokenB, alice.LedgerID, nil)
	if code != 409 {
		t.Fatalf("foreign read status: %d", code)
	}
	code, _ = server.call(t, "POST", "/v1/operations", tokenB, alice.LedgerID, batch{[]Operation{initial}})
	if code != 409 {
		t.Fatalf("foreign write status: %d", code)
	}
	code, _ = server.call(t, "GET", "/v1/changes", strings.Repeat("3", 64), "", nil)
	if code != 401 {
		t.Fatalf("unknown credential status: %d", code)
	}
	expectProblem(t, server.push(t, tokenB, bob.LedgerID, initial)[0], "invalid_record")
	independent := Operation{OpID: initial.OpID, Record: sampleEntry(51, 7477)}
	if result := server.push(t, tokenB, bob.LedgerID, independent)[0]; result.Change == nil || result.Change.Revision != 1 {
		t.Fatal("record IDs and operation IDs should be isolated by ledger")
	}

	edit := Operation{OpID: fixtureID(92), BaseRevision: first.Revision, Record: sampleEntry(51, 2150)}
	edit.Record.Entry.AccountID = account.Record.ID
	updated := server.push(t, tokenA, alice.LedgerID, edit)[0].Change
	if updated == nil || updated.Revision != 3 {
		t.Fatal("valid edit was not applied")
	}
	deletion := Operation{OpID: fixtureID(93), BaseRevision: first.Revision, Record: Record{
		ID: initial.Record.ID, Kind: "entry", Deleted: true,
	}}
	stale := server.push(t, tokenA, alice.LedgerID, deletion)[0]
	expectProblem(t, stale, "revision_conflict")
	if stale.Error.Current == nil || stale.Error.Current.Revision != 3 || stale.Error.Current.Record.Entry.AmountMinor != 2150 {
		t.Fatal("conflict omitted the current record")
	}
	deletion.BaseRevision = updated.Revision
	final := server.push(t, tokenA, alice.LedgerID, deletion)[0].Change
	if final == nil || final.Revision != 4 || !final.Record.Deleted || final.Record.Entry != nil {
		t.Fatal("deletion did not produce an empty tombstone")
	}
	var seen []int64
	cursor := int64(0)
	for {
		page := server.pull(t, tokenA, alice.LedgerID, cursor, 1)
		for _, change := range page.Changes {
			seen = append(seen, change.Revision)
		}
		cursor = page.Cursor
		if !page.HasMore {
			break
		}
	}
	if len(seen) != 4 || seen[0] != 1 || seen[3] != 4 {
		t.Fatalf("cursor skipped a committed change: %v", seen)
	}
	last := server.pull(t, tokenA, alice.LedgerID, cursor, 20)
	if last.Cursor != cursor || len(last.Changes) != 0 {
		t.Fatal("an unchanged cursor produced duplicate changes")
	}
	code, _ = server.call(t, "GET", "/v1/changes?after=100", tokenA, alice.LedgerID, nil)
	if code != 409 {
		t.Fatalf("ahead cursor status: %d", code)
	}
	t.Log("Verified two isolated ledgers, stable replay, stale-edit rejection, paginated pulls and a deletion marker")
}

func TestConcurrentPostgresRevisionsAreContiguous(t *testing.T) {
	server := newFixture(t)
	bound := server.pull(t, tokenA, "", 0, 20)
	const count = 18
	var group sync.WaitGroup
	errs := make(chan error, count)
	for n := 0; n < count; n++ {
		group.Go(func() {
			op := Operation{OpID: fixtureID(300 + n), Record: sampleEntry(400+n, int64(n+1))}
			code, body, err := server.request("POST", "/v1/operations", tokenA, bound.LedgerID, batch{[]Operation{op}})
			var reply batchResult
			if err == nil && (code != 200 || json.Unmarshal(body, &reply) != nil ||
				len(reply.Results) != 1 || reply.Results[0].Change == nil) {
				err = fmt.Errorf("write %d could not commit: HTTP %d", n, code)
			}
			errs <- err
		})
	}
	group.Wait()
	for i := 0; i < count; i++ {
		if err := <-errs; err != nil {
			t.Fatal(err)
		}
	}
	page := server.pull(t, tokenA, bound.LedgerID, 0, 100)
	if page.Cursor != count || len(page.Changes) != count {
		t.Fatal("a concurrent write was lost")
	}
	for i, change := range page.Changes {
		if change.Revision != int64(i+1) {
			t.Fatal("non-contiguous revision")
		}
	}
}

func fixtureID(n int) string { return fmt.Sprintf("a0000000-0000-4000-8000-%012x", n) }

func sampleEntry(id int, minor int64) Record {
	return Record{ID: fixtureID(id), Kind: "entry", Entry: &Entry{
		Type: "expense", AccountID: cashID, Currency: "CNY", AmountMinor: minor,
		Category: "food", Date: "2026-12-04", Note: "模拟消费",
	}}
}

func expectProblem(t *testing.T, reply operationResult, code string) {
	t.Helper()
	if reply.Change != nil || reply.Error == nil || reply.Error.Code != code {
		t.Fatalf("expected %s, got %+v", code, reply)
	}
}

type fixture struct{ *httptest.Server }

func fixtureCredentials(t *testing.T) []ledgerCredential {
	t.Helper()
	credentials, err := loadCredentials(fmt.Appendf(nil, `[{"name":"alice","token":"%s"},{"name":"bob","token":"%s"}]`, tokenA, tokenB))
	if err != nil {
		t.Fatal(err)
	}
	return credentials
}

func newFixture(t *testing.T) fixture {
	t.Helper()
	dsn := os.Getenv("YANLEDGER_TEST_DSN")
	if dsn == "" {
		t.Skip("set YANLEDGER_TEST_DSN to a disposable local PostgreSQL database")
	}
	ctx := context.Background()
	config, err := pgxpool.ParseConfig(dsn)
	if err != nil {
		t.Fatal("invalid test database configuration")
	}
	switch config.ConnConfig.Host {
	case "localhost", "127.0.0.1", "::1":
	default:
		t.Fatal("PostgreSQL integration fixture must be on loopback")
	}
	testID := make([]byte, 8)
	if _, err := rand.Read(testID); err != nil {
		t.Fatal(err)
	}
	namespace := "yanledger_test_" + hex.EncodeToString(testID)
	admin, err := pgxpool.NewWithConfig(ctx, config.Copy())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(admin.Close)
	if _, err := admin.Exec(ctx, "CREATE SCHEMA "+namespace); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _, _ = admin.Exec(ctx, "DROP SCHEMA "+namespace+" CASCADE") })
	config.ConnConfig.RuntimeParams["search_path"] = namespace
	pool, err := pgxpool.NewWithConfig(ctx, config)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(pool.Close)
	backend := store{pool}
	credentials := fixtureCredentials(t)
	if err := backend.migrate(ctx, credentials); err != nil {
		t.Fatal(err)
	}
	server := httptest.NewTLSServer(handler(backend, credentials))
	t.Cleanup(server.Close)
	return fixture{server}
}

func (server fixture) request(method, path, token, ledger string, input any) (int, []byte, error) {
	data, err := json.Marshal(input)
	if err != nil {
		return 0, nil, err
	}
	req, err := http.NewRequest(method, server.URL+path, bytes.NewReader(data))
	if err != nil {
		return 0, nil, err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	if ledger != "" {
		req.Header.Set(ledgerHeader, ledger)
	}
	response, err := server.Client().Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer response.Body.Close()
	content, err := io.ReadAll(response.Body)
	return response.StatusCode, content, err
}

func (server fixture) call(t *testing.T, method, path, token, ledger string, input any) (int, []byte) {
	t.Helper()
	status, body, err := server.request(method, path, token, ledger, input)
	if err != nil {
		t.Fatal(err)
	}
	return status, body
}

func (server fixture) pull(t *testing.T, token, ledger string, cursor int64, limit int) Page {
	t.Helper()
	status, body := server.call(t, "GET", fmt.Sprintf("/v1/changes?after=%d&limit=%d", cursor, limit), token, ledger, nil)
	var page Page
	if status != 200 || json.Unmarshal(body, &page) != nil {
		t.Fatalf("pull failed: HTTP %d %s", status, body)
	}
	return page
}

func (server fixture) push(t *testing.T, token, ledger string, operations ...Operation) []operationResult {
	t.Helper()
	status, body := server.call(t, "POST", "/v1/operations", token, ledger, batch{operations})
	var reply batchResult
	if status != 200 || json.Unmarshal(body, &reply) != nil || len(reply.Results) != len(operations) {
		t.Fatalf("push failed: HTTP %d %s", status, body)
	}
	return reply.Results
}

package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

const ledgerHeader = "X-Ledger-Id"

type batch struct {
	Operations []Operation `json:"operations"`
}

type operationResult struct {
	OpID   string   `json:"opId"`
	Change *Change  `json:"change,omitempty"`
	Error  *problem `json:"error,omitempty"`
}

type batchResult struct {
	Results []operationResult `json:"results"`
}

func handler(db store, credentials []ledgerCredential) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		if r.TLS == nil {
			writeJSON(w, http.StatusUpgradeRequired, &problem{Code: "https_required"})
			return
		}
		auth := r.Header.Values("Authorization")
		var scope string
		if len(auth) == 1 {
			token, ok := strings.CutPrefix(auth[0], "Bearer ")
			if ok && tokenPattern.MatchString(token) {
				digest := sha256.Sum256([]byte(token))
				for _, credential := range credentials {
					if subtle.ConstantTimeCompare(digest[:], credential.digest[:]) == 1 {
						scope = credential.name
					}
				}
			}
		}
		if scope == "" {
			w.Header().Set("WWW-Authenticate", `Bearer realm="YanLedger"`)
			writeJSON(w, http.StatusUnauthorized, &problem{Code: "unauthorized"})
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 8*time.Second)
		defer cancel()
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/v1/changes":
			db.getChanges(w, r.WithContext(ctx), scope)
		case r.Method == http.MethodPost && r.URL.Path == "/v1/operations":
			db.postOperations(w, r.WithContext(ctx), scope)
		default:
			writeJSON(w, http.StatusNotFound, &problem{Code: "not_found"})
		}
	})
}

func (s store) getChanges(w http.ResponseWriter, r *http.Request, scope string) {
	ledgerID := r.Header.Get(ledgerHeader)
	if ledgerID != "" && !validID.MatchString(ledgerID) {
		writeJSON(w, 400, &problem{Code: "invalid_ledger_id"})
		return
	}
	query := r.URL.Query()
	after, limit := int64(0), int64(100)
	var err error
	if query.Has("after") {
		after, err = strconv.ParseInt(query.Get("after"), 10, 64)
		if err != nil || after < 0 {
			writeJSON(w, 400, &problem{Code: "invalid_cursor"})
			return
		}
	}
	if query.Has("limit") {
		limit, err = strconv.ParseInt(query.Get("limit"), 10, 64)
		if err != nil || limit < 1 || limit > 100 {
			writeJSON(w, 400, &problem{Code: "invalid_limit"})
			return
		}
	}
	page, err := s.page(r.Context(), scope, ledgerID, after, int(limit))
	if err != nil {
		writeError(w, err)
		return
	}
	writeJSON(w, 200, page)
}

func (s store) postOperations(w http.ResponseWriter, r *http.Request, scope string) {
	ledgerID := r.Header.Get(ledgerHeader)
	if !validID.MatchString(ledgerID) {
		writeJSON(w, 400, &problem{Code: "invalid_ledger_id"})
		return
	}
	var request batch
	if !readJSON(w, r, &request) || len(request.Operations) < 1 || len(request.Operations) > 20 {
		writeJSON(w, 400, &problem{Code: "invalid_batch"})
		return
	}
	ids := make(map[string]bool, len(request.Operations))
	for _, operation := range request.Operations {
		if !validID.MatchString(operation.OpID) || ids[operation.OpID] {
			writeJSON(w, 400, &problem{Code: "invalid_batch"})
			return
		}
		ids[operation.OpID] = true
	}
	output := batchResult{Results: make([]operationResult, 0, len(request.Operations))}
	for _, operation := range request.Operations {
		change, err := s.apply(r.Context(), scope, ledgerID, operation)
		if err == nil {
			output.Results = append(output.Results, operationResult{OpID: operation.OpID, Change: &change})
			continue
		}
		var p *problem
		if !errors.As(err, &p) || p.Code == "ledger_mismatch" {
			writeError(w, err)
			return
		}
		output.Results = append(output.Results, operationResult{OpID: operation.OpID, Error: p})
	}
	writeJSON(w, 200, output)
}

func readJSON(w http.ResponseWriter, r *http.Request, value any) bool {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 64*1024))
	if err != nil || !utf8.Valid(body) {
		return false
	}
	return decodeJSON(body, value)
}

func decodeJSON(body []byte, value any) bool {
	dec := json.NewDecoder(bytes.NewReader(body))
	dec.DisallowUnknownFields()
	return dec.Decode(value) == nil && dec.Decode(new(any)) == io.EOF
}

func writeError(w http.ResponseWriter, err error) {
	var p *problem
	if errors.As(err, &p) {
		writeJSON(w, p.status, p)
		return
	}
	// PostgreSQL errors can contain transaction data and connection settings.
	log.Printf("request failed (%T)", err)
	writeJSON(w, 500, &problem{Code: "internal_error"})
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

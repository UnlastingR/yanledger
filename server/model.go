package main

import (
	"errors"
	"regexp"
	"strings"
	"time"
	"unicode/utf8"
)

const (
	cashID    = "00000000-0000-4000-8000-000000000001"
	bankID    = "00000000-0000-4000-8000-000000000002"
	maxAmount = 999_999_999_999_999
)

var (
	validID      = regexp.MustCompile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
	tokenPattern = regexp.MustCompile("^[0-9a-f]{64}$")
	categories   = map[string]map[string]bool{
		"expense": {"food": true, "transport": true, "shopping": true, "housing": true, "other_expense": true},
		"income":  {"salary": true, "bonus": true, "other_income": true},
	}
	currencies = map[string]bool{"CNY": true, "USD": true, "JPY": true, "KWD": true}
)

type Record struct {
	ID        string   `json:"id"`
	Kind      string   `json:"kind"`
	Deleted   bool     `json:"deleted"`
	CreatedAt int64    `json:"createdAt,omitempty"`
	Account   *Account `json:"account,omitempty"`
	Entry     *Entry   `json:"entry,omitempty"`
}

type Account struct {
	Name     string `json:"name"`
	Currency string `json:"currency"`
}

type Entry struct {
	Type        string `json:"type"`
	AmountMinor int64  `json:"amountMinor"`
	Currency    string `json:"currency"`
	AccountID   string `json:"accountId"`
	ToAccountID string `json:"toAccountId,omitempty"`
	Category    string `json:"category,omitempty"`
	Date        string `json:"date"`
	Note        string `json:"note,omitempty"`
}

type Operation struct {
	OpID         string `json:"opId"`
	BaseRevision int64  `json:"baseRevision"`
	Record       Record `json:"record"`
}

type Change struct {
	Revision int64  `json:"revision"`
	OpID     string `json:"opId"`
	Record   Record `json:"record"`
}

type Page struct {
	LedgerID string   `json:"ledgerId"`
	Cursor   int64    `json:"cursor"`
	HasMore  bool     `json:"hasMore"`
	Changes  []Change `json:"changes"`
}

func (op Operation) validate() error {
	record := op.Record
	if !validID.MatchString(op.OpID) || !validID.MatchString(record.ID) || op.BaseRevision < 0 {
		return errors.New("invalid operation ID, record ID, or base revision")
	}
	if record.CreatedAt < 0 {
		return errors.New("invalid creation time")
	}
	if record.ID == cashID || record.ID == bankID {
		return errors.New("built-in accounts are immutable")
	}
	switch record.Kind {
	case "account":
		if op.BaseRevision != 0 || record.CreatedAt != 0 || record.Deleted || record.Account == nil || record.Entry != nil {
			return errors.New("custom accounts can only be created")
		}
		name := record.Account.Name
		if invalidText(name, 32) || strings.TrimSpace(name) == "" || !currencies[record.Account.Currency] {
			return errors.New("invalid account name or currency")
		}
	case "entry":
		if record.Account != nil || record.Deleted != (record.Entry == nil) {
			return errors.New("invalid entry payload")
		}
		if record.Deleted {
			if op.BaseRevision == 0 || record.CreatedAt != 0 {
				return errors.New("a deletion requires an existing revision")
			}
			return nil
		}
		return record.Entry.validate()
	default:
		return errors.New("unknown record kind")
	}
	return nil
}

func invalidText(value string, maxRunes int) bool {
	return !utf8.ValidString(value) || utf8.RuneCountInString(value) > maxRunes || strings.IndexByte(value, 0) >= 0
}

func (entry Entry) validate() error {
	if entry.AmountMinor <= 0 || entry.AmountMinor > maxAmount || !currencies[entry.Currency] || !validID.MatchString(entry.AccountID) {
		return errors.New("invalid amount or account ID")
	}
	date, err := time.Parse("2006-01-02", entry.Date)
	if err != nil || date.Year() < 1 || date.Format("2006-01-02") != entry.Date || invalidText(entry.Note, 240) {
		return errors.New("invalid date or note")
	}
	if entry.Type == "transfer" {
		if !validID.MatchString(entry.ToAccountID) || entry.ToAccountID == entry.AccountID || entry.Category != "" {
			return errors.New("invalid transfer accounts or category")
		}
	} else if entry.ToAccountID != "" || !categories[entry.Type][entry.Category] {
		return errors.New("invalid entry type or category")
	}
	return nil
}

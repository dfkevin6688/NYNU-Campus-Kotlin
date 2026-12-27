package hot

import (
	"errors"
	"time"
)

const (
	SourceLabel     = "校园集市 · 24小时热点"
	SlotMorning     = "morning"
	SlotEvening     = "evening"
	SlotLabelAM     = "上午场"
	SlotLabelPM     = "下午场"
	ScopeFull       = "full"
	ScopeSummary    = "summary"
	StatusOK        = "ok"
	StatusFailed    = "failed"
	StatusSuccess   = "success"
	StatusPartial   = "partial"
	StatusPending   = "pending"
	StatusRunning   = "running"
	StatusSucceed   = "succeeded"
	StatusSkipped   = "skipped"
	TokenStateOK    = "ok"
	TokenStateInv   = "invalid"
	TokenStateUnk   = "unknown"
	DefaultAlias    = "nynu"
	DefaultTimezone = "Asia/Shanghai"
	TriggerSchedule = "schedule"
	TriggerRetry    = "retry"
	TriggerManual   = "manual"
	TriggerRefresh  = "token_refresh"
)

var (
	// ErrBusy is returned when a capture is already running.
	ErrBusy = errors.New("hot: capture already running")
	// ErrNoSnapshot is returned when no snapshot has been published yet.
	ErrNoSnapshot = errors.New("hot: no snapshot available")
	// ErrDisabled is returned when display has been switched off.
	ErrDisabled = errors.New("hot: display disabled")
	// ErrTokenInvalid is returned when the current token is marked invalid.
	ErrTokenInvalid = errors.New("hot: token invalid")
	// ErrSnapshotNotFound is returned for unknown snapshot ids.
	ErrSnapshotNotFound = errors.New("hot: snapshot not found")
)

// Board is the normalized payload stored in hot_snapshots.payload_json and
// served to clients. Field names match the Android HotBoard parser.
type Board struct {
	UpdatedAt    string `json:"updatedAt"`
	Source       string `json:"source"`
	Date         string `json:"date"`
	Slot         string `json:"slot"`
	CapturedAt   string `json:"capturedAt"`
	ContentScope string `json:"contentScope"`
	SnapshotID   int64  `json:"snapshotId,omitempty"`
	Items        []Item `json:"items"`
}

type Item struct {
	Rank             int       `json:"rank"`
	RankShow         string    `json:"rankShow"`
	ThreadID         string    `json:"threadId"`
	Title            string    `json:"title"`
	Excerpt          string    `json:"excerpt"`
	Cate             string    `json:"cate"`
	HotText          string    `json:"hotText"`
	HotVal           int       `json:"hotVal"`
	Likes            int       `json:"likes"`
	CommentsCount    int       `json:"commentsCount"`
	Views            int       `json:"views"`
	PostTime         string    `json:"postTime"`
	Thumb            string    `json:"thumb"`
	Nickname         string    `json:"nickname"`
	IsAnon           bool      `json:"isAnon"`
	AuthorAvatar     string    `json:"authorAvatar"`
	AuthorLevel      string    `json:"authorLevel"`
	DetailIncomplete bool      `json:"detailIncomplete"`
	DetailStatus     string    `json:"detailStatus"`
	CommentsStatus   string    `json:"commentsStatus"`
	CommentsCollected int      `json:"commentsCollected"`
	Detail           Detail    `json:"detail"`
	CommentTotal     int       `json:"commentTotal"`
	Comments         []Comment `json:"comments"`
}

type Detail struct {
	Content  string   `json:"content"`
	Images   []string `json:"images"`
	PostTime string   `json:"postTime"`
	ShortURL string   `json:"shortUrl"`
	Views    int      `json:"views"`
	Likes    int      `json:"likes"`
}

type Comment struct {
	ID       string  `json:"id"`
	Nickname string  `json:"nickname"`
	Avatar   string  `json:"avatar"`
	Content  string  `json:"content"`
	Time     string  `json:"time"`
	Likes    int     `json:"likes"`
	IsAnon   bool    `json:"isAnon"`
	IsAuthor bool    `json:"isAuthor"`
	Replies  []Reply `json:"replies"`
}

type Reply struct {
	ID       string `json:"id"`
	Nickname string `json:"nickname"`
	Avatar   string `json:"avatar"`
	Content  string `json:"content"`
	Time     string `json:"time"`
	Likes    int    `json:"likes"`
	IsAnon   bool   `json:"isAnon"`
	IsAuthor bool   `json:"isAuthor"`
	ReplyTo  string `json:"replyTo"`
}

// TopItem is the compact summary kept in hot_snapshots.top_json.
type TopItem struct {
	Rank          int    `json:"rank"`
	Title         string `json:"title"`
	HotText       string `json:"hotText"`
	CommentsCount int    `json:"commentsCount"`
}

// Config is the persisted operator configuration (token + switches).
type Config struct {
	Alias                string `json:"alias"`
	UserToken            string `json:"user_token"`
	TokenUpdatedAt       string `json:"token_updated_at,omitempty"`
	TokenLastValidatedAt string `json:"token_last_validated_at,omitempty"`
	TokenState           string `json:"token_state"`
	CrawlEnabled         bool   `json:"crawl_enabled"`
	DisplayEnabled       bool   `json:"display_enabled"`
	ContentScope         string `json:"content_scope"`
}

// Snapshot is a stored board with metadata.
type Snapshot struct {
	ID           int64
	Date         string
	Slot         string
	CapturedAt   string
	ItemCount    int
	Top          []TopItem
	Board        Board
}

// HistoryEntry is one row of the history catalog (top summary only).
type HistoryEntry struct {
	SnapshotID int64     `json:"snapshotId"`
	Date       string    `json:"date"`
	Slot       string    `json:"slot"`
	CapturedAt string    `json:"capturedAt"`
	ItemCount  int       `json:"itemCount"`
	Top        []TopItem `json:"top"`
}

// RunStatus is persisted in hot_runs.
type RunStatus struct {
	ID             int64
	StartedAt      string
	FinishedAt     string
	Trigger        string
	Date           string
	Slot           string
	Status         string
	ErrorCode      string
	ErrorMessage   string
	DurationMs     int64
	SnapshotID     int64
	DetailOK       int
	DetailTotal    int
	CommentsOK     int
	CommentsTotal  int
}

// SlotInfo is one scheduled slot row.
type SlotInfo struct {
	Date         string `json:"date"`
	Slot         string `json:"slot"`
	PlannedAt    string `json:"plannedAt"`
	Status       string `json:"status"`
	Attempts     int    `json:"attempts"`
	NextRetryAt  string `json:"nextRetryAt,omitempty"`
	SnapshotID   int64  `json:"snapshotId,omitempty"`
}

// Status is returned by the admin status endpoint.
type Status struct {
	CrawlEnabled         bool          `json:"crawlEnabled"`
	DisplayEnabled       bool          `json:"displayEnabled"`
	ContentScope         string        `json:"contentScope"`
	TokenState           string        `json:"tokenState"`
	TokenUpdatedAt       string        `json:"tokenUpdatedAt,omitempty"`
	TokenLastValidatedAt string        `json:"tokenLastValidatedAt,omitempty"`
	Fetching             bool          `json:"fetching"`
	LastSuccessAt        string        `json:"lastSuccessAt,omitempty"`
	ConsecutiveFailures  int           `json:"consecutiveFailures"`
	LastRun              *RunStatus    `json:"lastRun,omitempty"`
	LastSnapshot         *HistoryEntry `json:"lastSnapshot,omitempty"`
	NextRuns             []SlotInfo    `json:"nextRuns"`
	HiddenCount          int           `json:"hiddenCount"`
}

// captureResult carries per-capture completeness counters for hot_runs.
type captureResult struct {
	board         Board
	detailOK      int
	detailTotal   int
	commentsOK    int
	commentsTotal int
	status        string
}

func nowRFC3339(t time.Time) string { return t.Format(time.RFC3339) }

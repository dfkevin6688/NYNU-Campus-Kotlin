// Package zanao is a read-only client for the web API used by the 校园集市 H5
// page (c.zanao.com/sc-api). It only talks to the public, read-only endpoints
// needed by the 24h hot list: hot list, thread detail and comments.
package zanao

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

const (
	DefaultBaseURL = "https://c.zanao.com/sc-api"
	DefaultAlias   = "nynu"
	defaultUA      = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
)

var (
	// ErrAuth means the user_token cookie is missing, expired or rejected (errno 20).
	ErrAuth = errors.New("zanao: session expired")
	// ErrNotFound means the endpoint/route does not exist (errno 3).
	ErrNotFound = errors.New("zanao: endpoint not found")
	// ErrBadResponse means the upstream returned malformed or unexpected data.
	ErrBadResponse = errors.New("zanao: bad response")
)

// APIError is a normalized upstream business error. Message is the upstream
// errmsg only; it never contains credentials or request headers.
type APIError struct {
	Endpoint string
	Errno    int
	Message  string
}

func (e *APIError) Error() string {
	return fmt.Sprintf("zanao %s: errno=%d %s", e.Endpoint, e.Errno, e.Message)
}

// Client is a read-only web API client. A Client is bound to a single token and alias.
type Client struct {
	BaseURL string
	Alias   string
	Token   string
	HTTP    *http.Client
}

// NewClient builds a client with sane timeouts. An empty baseURL uses DefaultBaseURL.
func NewClient(token, alias string) *Client {
	if strings.TrimSpace(alias) == "" {
		alias = DefaultAlias
	}
	return &Client{
		BaseURL: DefaultBaseURL,
		Alias:   alias,
		Token:   token,
		HTTP:    &http.Client{Timeout: 20 * time.Second},
	}
}

func (c *Client) baseURL() string {
	if c.BaseURL != "" {
		return strings.TrimRight(c.BaseURL, "/")
	}
	return DefaultBaseURL
}

func (c *Client) httpClient() *http.Client {
	if c.HTTP != nil {
		return c.HTTP
	}
	return &http.Client{Timeout: 20 * time.Second}
}

// get performs a GET request and returns data after validating errno.
func (c *Client) get(ctx context.Context, endpoint string, query url.Values) (map[string]any, error) {
	u := c.baseURL() + endpoint
	if len(query) > 0 {
		u += "?" + query.Encode()
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, fmt.Errorf("zanao %s: build request: %w", endpoint, err)
	}
	req.Header.Set("Cookie", "user_token="+c.Token)
	req.Header.Set("X-Sc-Client", "h5")
	req.Header.Set("X-Sc-Alias", c.Alias)
	req.Header.Set("X-Requested-With", "XMLHttpRequest")
	req.Header.Set("Origin", "https://c.zanao.com")
	req.Header.Set("Referer", "https://c.zanao.com/p/home?cid="+url.QueryEscape(c.Alias))
	req.Header.Set("Accept", "application/json, text/plain, */*")
	req.Header.Set("User-Agent", defaultUA)

	resp, err := c.httpClient().Do(req)
	if err != nil {
		return nil, fmt.Errorf("zanao %s: request failed: %w", endpoint, err)
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return nil, fmt.Errorf("zanao %s: read body: %w", endpoint, err)
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("zanao %s: http %d", endpoint, resp.StatusCode)
	}
	dec := json.NewDecoder(strings.NewReader(string(raw)))
	dec.UseNumber()
	var env struct {
		Errno  int             `json:"errno"`
		Errmsg string          `json:"errmsg"`
		Data   json.RawMessage `json:"data"`
	}
	if err := dec.Decode(&env); err != nil {
		return nil, fmt.Errorf("%w: %s: %v", ErrBadResponse, endpoint, err)
	}
	if env.Errno == 20 {
		return nil, &APIError{Endpoint: endpoint, Errno: env.Errno, Message: env.Errmsg}
	}
	if env.Errno != 0 {
		if env.Errno == 3 {
			return nil, errors.Join(ErrNotFound, &APIError{Endpoint: endpoint, Errno: env.Errno, Message: env.Errmsg})
		}
		return nil, &APIError{Endpoint: endpoint, Errno: env.Errno, Message: env.Errmsg}
	}
	data, err := decodeMap(env.Data)
	if err != nil {
		return nil, fmt.Errorf("%w: %s data: %v", ErrBadResponse, endpoint, err)
	}
	return data, nil
}

// IsAuthError reports whether err is (or wraps) an expired/invalid session error.
func IsAuthError(err error) bool {
	if err == nil {
		return false
	}
	if errors.Is(err, ErrAuth) {
		return true
	}
	var apiErr *APIError
	if errors.As(err, &apiErr) && apiErr.Errno == 20 {
		return true
	}
	return false
}

// HotThread is one row of the 24h hot list.
type HotThread struct {
	ThreadID      string
	Title         string
	Excerpt       string
	Cate          string
	HotText       string
	HotRank       int
	HotVal        int
	Likes         int
	CommentCount  int
	Views         int
	PostTime      string
	Thumb         string
	Nickname      string
	Avatar        string
	AuthorLevel   string
	IsAnon        bool
	HotRankShow   string
	ImagePaths    []string
}

// Hot fetches the 24h hot list.
func (c *Client) Hot(ctx context.Context, count int) ([]HotThread, error) {
	if count <= 0 {
		count = 10
	}
	q := url.Values{}
	q.Set("count", strconv.Itoa(count))
	q.Set("type", "3")
	q.Set("isIOS", "false")
	data, err := c.get(ctx, "/thread/hot", q)
	if err != nil {
		return nil, err
	}
	rows := asSlice(data["list"])
	out := make([]HotThread, 0, len(rows))
	for i, raw := range rows {
		m := asMap(raw)
		if m == nil {
			continue
		}
		title := strings.TrimSpace(asString(m["title"]))
		id := asString(m["thread_id"])
		if title == "" || id == "" {
			continue
		}
		imgs := asStringSlice(m["img_paths"])
		rank := asInt(m["hot_rank"])
		if rank <= 0 {
			rank = i + 1
		}
		avatar := normalizeURL(asString(m["headimgurl"]))
		t := HotThread{
			ThreadID: id, Title: title, Excerpt: strings.TrimSpace(asString(m["content"])),
			Cate: strings.TrimSpace(asString(m["cate_name"])), HotText: strings.TrimSpace(asString(m["hot_text"])),
			HotRank: rank, HotVal: asInt(m["hot_val"]), Likes: asInt(m["l_count"]),
			CommentCount: asInt(m["c_count"]), Views: asInt(m["view_count"]),
			PostTime: strings.TrimSpace(asString(m["post_time"])), Nickname: asString(m["nickname"]),
			Avatar: avatar, AuthorLevel: asString(m["user_level_title"]), IsAnon: asBool(m["is_anon"]),
			HotRankShow: asString(m["hot_rank_show"]), ImagePaths: imgs,
		}
		if len(imgs) > 0 {
			t.Thumb = imgs[0]
		}
		if t.HotRankShow == "" {
			t.HotRankShow = fmt.Sprintf("%02d", rank)
		}
		out = append(out, t)
	}
	return out, nil
}

// ThreadDetail is the full content of one thread.
type ThreadDetail struct {
	ThreadID    string
	Title       string
	Content     string
	Images      []string
	Nickname    string
	Avatar      string
	IsAnon      bool
	PostTime    string
	PTTime      string
	Views       int
	Likes       int
	ShortURL    string
	Cate        string
	AuthorLevel string
}

// ThreadInfo fetches the thread detail. The web endpoint requires both id and url.
func (c *Client) ThreadInfo(ctx context.Context, threadID, shortURL string) (ThreadDetail, error) {
	if strings.TrimSpace(shortURL) == "" {
		shortURL = fmt.Sprintf("https://c.zanao.com/view/info/%s?cid=%s", threadID, url.QueryEscape(c.Alias))
	}
	q := url.Values{}
	q.Set("id", threadID)
	q.Set("url", shortURL)
	data, err := c.get(ctx, "/thread/info", q)
	if err != nil {
		return ThreadDetail{}, err
	}
	m := asMap(data["detail"])
	if m == nil {
		m = data
	}
	d := ThreadDetail{
		ThreadID: asString(m["thread_id"]), Title: strings.TrimSpace(asString(m["title"])),
		Content: asString(m["content"]), Images: asStringSlice(m["img_paths"]),
		Nickname: asString(m["nickname"]), Avatar: normalizeURL(asString(m["headimgurl"])),
		IsAnon: asBool(m["is_anon"]), PostTime: asString(m["post_time"]), PTTime: asString(m["pt_time"]),
		Views: asInt(m["view_count"]), Likes: asInt(m["like_num"]), ShortURL: asString(m["short_url"]),
		Cate: strings.TrimSpace(asString(m["cate_name"])), AuthorLevel: asString(m["user_level_title"]),
	}
	if d.ThreadID == "" {
		d.ThreadID = threadID
	}
	if d.ShortURL == "" {
		d.ShortURL = shortURL
	}
	return d, nil
}

// Reply is a nested reply inside a comment.
type Reply struct {
	ID        string
	Nickname  string
	Avatar    string
	Content   string
	Time      string
	Likes     int
	IsAnon    bool
	IsAuthor  bool
	ReplyTo   string
}

// Comment is a top-level comment.
type Comment struct {
	ID       string
	Nickname string
	Avatar   string
	Content  string
	Time     string
	Likes    int
	IsAnon   bool
	IsAuthor bool
	Replies  []Reply
}

// CommentPage is one page of comments.
type CommentPage struct {
	Total int
	List  []Comment
}

// Comments fetches the comment list (page 1 is enough for ordinary threads).
func (c *Client) Comments(ctx context.Context, threadID string, page int) (CommentPage, error) {
	if page <= 0 {
		page = 1
	}
	q := url.Values{}
	q.Set("id", threadID)
	q.Set("page", strconv.Itoa(page))
	data, err := c.get(ctx, "/comment/list", q)
	if err != nil {
		return CommentPage{}, err
	}
	pageOut := CommentPage{Total: asInt(data["total"])}
	for _, raw := range asSlice(data["list"]) {
		m := asMap(raw)
		if m == nil || asBool(m["is_hide"]) {
			continue
		}
		content := strings.TrimSpace(asString(m["content"]))
		if content == "" {
			continue
		}
		cm := Comment{
			ID: asString(m["comment_id"]), Nickname: asString(m["nickname"]),
			Avatar: normalizeURL(asString(m["headimgurl"])), Content: content,
			Time: asString(m["post_time_text"]), Likes: asInt(m["like_num"]),
			IsAnon: asBool(m["is_anon"]), IsAuthor: asBool(m["is_author"]),
		}
		for _, rr := range asSlice(m["reply_list"]) {
			rm := asMap(rr)
			if rm == nil || asBool(rm["is_hide"]) {
				continue
			}
			text := strings.TrimSpace(asString(rm["content"]))
			if text == "" {
				continue
			}
			cm.Replies = append(cm.Replies, Reply{
				ID: asString(rm["comment_id"]), Nickname: asString(rm["nickname"]),
				Avatar: normalizeURL(asString(rm["headimgurl"])), Content: text,
				Time: asString(rm["post_time_text"]), Likes: asInt(rm["like_num"]),
				IsAnon: asBool(rm["is_anon"]), IsAuthor: asBool(rm["is_author"]),
				ReplyTo: asString(rm["reply_nickname"]),
			})
		}
		pageOut.List = append(pageOut.List, cm)
	}
	return pageOut, nil
}

func normalizeURL(raw string) string {
	s := strings.TrimSpace(raw)
	if strings.HasPrefix(s, "http://") {
		return "https://" + strings.TrimPrefix(s, "http://")
	}
	return s
}

func decodeMap(raw json.RawMessage) (map[string]any, error) {
	if len(raw) == 0 || string(raw) == "null" {
		return map[string]any{}, nil
	}
	dec := json.NewDecoder(strings.NewReader(string(raw)))
	dec.UseNumber()
	var m map[string]any
	if err := dec.Decode(&m); err != nil {
		return nil, err
	}
	if m == nil {
		m = map[string]any{}
	}
	return m, nil
}

func asMap(v any) map[string]any {
	m, _ := v.(map[string]any)
	return m
}

func asSlice(v any) []any {
	s, _ := v.([]any)
	return s
}

func asStringSlice(v any) []string {
	items := asSlice(v)
	out := make([]string, 0, len(items))
	for _, it := range items {
		if s := asString(it); s != "" {
			out = append(out, s)
		}
	}
	return out
}

func asString(v any) string {
	switch t := v.(type) {
	case string:
		return t
	case json.Number:
		return t.String()
	case float64:
		return strconv.FormatFloat(t, 'f', -1, 64)
	case bool:
		return strconv.FormatBool(t)
	default:
		return ""
	}
}

func asInt(v any) int {
	switch t := v.(type) {
	case json.Number:
		if i, err := t.Int64(); err == nil {
			return int(i)
		}
		if f, err := t.Float64(); err == nil {
			return int(f)
		}
	case float64:
		return int(t)
	case bool:
		if t {
			return 1
		}
	case string:
		s := strings.TrimSpace(t)
		if i, err := strconv.ParseInt(s, 10, 64); err == nil {
			return int(i)
		}
		if f, err := strconv.ParseFloat(s, 64); err == nil {
			return int(f)
		}
	}
	return 0
}

func asBool(v any) bool {
	switch t := v.(type) {
	case bool:
		return t
	case string:
		s := strings.ToLower(strings.TrimSpace(t))
		return s == "1" || s == "true" || s == "yes"
	case json.Number:
		i, _ := t.Int64()
		return i != 0
	case float64:
		return t != 0
	}
	return false
}

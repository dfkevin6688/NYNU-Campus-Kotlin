package zanao

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestClientReadEndpoints(t *testing.T) {
	var seenHot, seenInfo, seenComments string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if got := r.Header.Get("Cookie"); got != "user_token=testtoken" {
			t.Errorf("cookie header = %q", got)
		}
		if got := r.Header.Get("X-Sc-Client"); got != "h5" {
			t.Errorf("X-Sc-Client = %q", got)
		}
		if got := r.Header.Get("X-Sc-Alias"); got != "nynu" {
			t.Errorf("X-Sc-Alias = %q", got)
		}
		q := r.URL.Query()
		switch r.URL.Path {
		case "/sc-api/thread/hot":
			seenHot = q.Get("count") + "/" + q.Get("type") + "/" + q.Get("isIOS")
			_, _ = w.Write([]byte(`{"errno":0,"errmsg":"","data":{"list":[
				{"thread_id":"t1","title":"测试帖","content":"摘要","cate_name":"打听求助","hot_text":"1.3W","hot_val":"167","hot_rank":1,"hot_rank_show":"01","l_count":"95","c_count":"55","view_count":13032,"post_time":"15:14","img_paths":["upload/a.jpg"],"nickname":"同学A","headimgurl":"http://b1.cdn.zanao.com/a.jpg@!sm_w100_h100","user_level_title":"高中生","contact_phone":"secret"},
				{"thread_id":"","title":"skip","content":"x"},
				{"thread_id":"t2","title":"第二帖","hot_rank":2}
			]}}`))
		case "/sc-api/thread/info":
			seenInfo = q.Get("id") + "|" + q.Get("url")
			_, _ = w.Write([]byte(`{"errno":0,"data":{"detail":{"thread_id":"t1","title":"测试帖","content":"完整正文","img_paths":["upload/a.jpg"],"nickname":"同学A","headimgurl":"http://b1.cdn.zanao.com/a.jpg@!sm_w100_h100","is_anon":false,"post_time":"15:14","pt_time":"2026/12/27 15:14","view_count":14169,"like_num":"97","short_url":"https://c.zanao.com/view/info/t1?cid=nynu","cate_name":"打听求助","user_level_title":"高中生","contact_phone":"secret","user_id":"42"}}}`))
		case "/sc-api/comment/list":
			seenComments = q.Get("id") + "|" + q.Get("page")
			_, _ = w.Write([]byte(`{"errno":0,"data":{"total":3,"list":[
				{"comment_id":"c1","nickname":"甲","headimgurl":"https://b1.cdn.zanao.com/c1.jpg@!sm_w100_h100","content":"顶层评论","post_time_text":"16:05","like_num":"14","is_author":false,"reply_list":[
					{"comment_id":"r1","nickname":"乙","content":"楼中楼回复","post_time_text":"16:10","like_num":"2","reply_nickname":"甲","headimgurl":"https://b1.cdn.zanao.com/r1.jpg@!sm_w100_h100"},
					{"comment_id":"r2","content":"","is_hide":true}
				]},
				{"comment_id":"c2","content":"隐藏评论","is_hide":true},
				{"comment_id":"c3","content":"没有楼中楼","post_time_text":"17:00","reply_list":[]}
			]}}`))
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	c := NewClient("testtoken", "nynu")
	c.BaseURL = srv.URL + "/sc-api"
	ctx := context.Background()

	list, err := c.Hot(ctx, 10)
	if err != nil {
		t.Fatalf("Hot: %v", err)
	}
	if len(list) != 2 {
		t.Fatalf("Hot rows = %d, want 2", len(list))
	}
	if seenHot != "10/3/false" {
		t.Errorf("hot query = %q", seenHot)
	}
	first := list[0]
	if first.ThreadID != "t1" || first.Title != "测试帖" || first.HotVal != 167 || first.Likes != 95 || first.CommentCount != 55 || first.Views != 13032 {
		t.Errorf("parsed thread mismatch: %+v", first)
	}
	if first.Thumb != "upload/a.jpg" || first.Avatar != "https://b1.cdn.zanao.com/a.jpg@!sm_w100_h100" {
		t.Errorf("media fields mismatch: %+v", first)
	}
	if list[1].HotRank != 2 || list[1].HotRankShow != "02" {
		t.Errorf("fallback rank mismatch: %+v", list[1])
	}

	detail, err := c.ThreadInfo(ctx, "t1", "")
	if err != nil {
		t.Fatalf("ThreadInfo: %v", err)
	}
	wantInfo := "t1|https://c.zanao.com/view/info/t1?cid=nynu"
	if seenInfo != wantInfo {
		t.Errorf("info query = %q, want %q", seenInfo, wantInfo)
	}
	if detail.Content != "完整正文" || detail.Views != 14169 || detail.Likes != 97 || detail.ShortURL == "" {
		t.Errorf("detail mismatch: %+v", detail)
	}
	if detail.PTTime != "2026/12/27 15:14" {
		t.Errorf("pt_time = %q", detail.PTTime)
	}

	page, err := c.Comments(ctx, "t1", 1)
	if err != nil {
		t.Fatalf("Comments: %v", err)
	}
	if seenComments != "t1|1" {
		t.Errorf("comments query = %q", seenComments)
	}
	if page.Total != 3 || len(page.List) != 2 {
		t.Fatalf("comments parsed total=%d list=%d, want 3/2", page.Total, len(page.List))
	}
	if len(page.List[0].Replies) != 1 || page.List[0].Replies[0].ReplyTo != "甲" || page.List[0].Replies[0].Content != "楼中楼回复" {
		t.Errorf("replies mismatch: %+v", page.List[0].Replies)
	}
}

func TestClientAuthAndErrors(t *testing.T) {
	mode := "auth"
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch mode {
		case "auth":
			_, _ = w.Write([]byte(`{"errno":20,"errmsg":"登录中...","data":[]}`))
		case "bad":
			_, _ = w.Write([]byte(`{"errno":10,"errmsg":"帖子链接非法","data":[]}`))
		case "garbage":
			_, _ = w.Write([]byte(`not-json`))
		}
	}))
	defer srv.Close()
	c := NewClient("tok", "nynu")
	c.BaseURL = srv.URL + "/sc-api"
	ctx := context.Background()

	if _, err := c.Hot(ctx, 10); !IsAuthError(err) {
		t.Fatalf("errno 20 should be auth error, got %v", err)
	}
	if _, err := c.Hot(ctx, 10); !IsAuthError(err) {
		t.Fatalf("second auth attempt: %v", err)
	}
	mode = "bad"
	_, err := c.ThreadInfo(ctx, "t1", "")
	if err == nil || IsAuthError(err) {
		t.Fatalf("errno 10 should not be auth error, got %v", err)
	}
	if !strings.Contains(err.Error(), "帖子链接非法") {
		t.Errorf("unexpected error text: %v", err)
	}
	if ok := asInt(json.Number("5")); ok != 5 {
		t.Errorf("asInt failed")
	}
	mode = "garbage"
	if _, err := c.Hot(ctx, 10); err == nil {
		t.Fatalf("garbage response should fail")
	}
}

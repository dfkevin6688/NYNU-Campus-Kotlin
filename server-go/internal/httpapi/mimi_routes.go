package httpapi

type v2Arg struct {
	Key      string
	Def      any
	Required bool
}

type v2Route struct {
	Op     string
	Legacy string
	Quota  int
	Fn     string
	Args   []v2Arg
	Status int
	Large  bool
}

func opt(key string, def any) v2Arg { return v2Arg{Key: key, Def: def} }
func req(key string) v2Arg          { return v2Arg{Key: key, Required: true} }

var v2Routes = map[string]*v2Route{
	"device": {Op: "device", Legacy: "/v1/device", Quota: 40, Fn: "register_device", Status: 200, Args: []v2Arg{
		opt("code", ""), opt("legacy_token", ""), opt("identity_migration", nil)}},
	"catalog": {Op: "catalog", Legacy: "/v1/cats/catalog", Quota: 120, Fn: "@catalog", Status: 200, Args: []v2Arg{
		opt("cover_ids", nil)}},
	"updates": {Op: "updates", Legacy: "/v1/cats/updates", Quota: 120, Fn: "cat_updates", Status: 200, Args: []v2Arg{
		opt("known", nil), opt("version", nil), opt("sightings_cat_id", nil)}},
	"detail": {Op: "detail", Legacy: "/v1/cats/catalog", Quota: 120, Fn: "@detail", Status: 200, Args: []v2Arg{
		req("cat_id")}},
	"gallery": {Op: "gallery", Legacy: "/v1/cats/gallery", Quota: 60, Fn: "@gallery", Status: 200, Args: []v2Arg{
		req("cat_id"), opt("before", nil), opt("limit", int64(6)), opt("revision", nil)}},
	"ranking":   {Op: "ranking", Legacy: "/v1/cats/ranking", Quota: 120, Fn: "cat_ranking", Status: 200},
	"sightings": {Op: "sightings", Legacy: "/v1/cats/sightings", Quota: 60, Fn: "@sightings", Status: 200, Args: []v2Arg{req("cat_id"), opt("limit", int64(20)), opt("cursor", nil), opt("sightings_version", nil)}},
	"vote": {Op: "vote", Legacy: "/v1/cats/vote", Quota: 60, Fn: "cat_vote", Status: 200, Args: []v2Arg{
		req("cat_id"), opt("cat_name", ""), opt("votes", int64(1)), opt("cancel", false)}},
	"photo/original": {Op: "photo/original", Legacy: "/v1/cats/photo", Quota: 240, Fn: "@original", Status: 200, Args: []v2Arg{
		req("photo_id")}},
	"photo/preview": {Op: "photo/preview", Legacy: "/v1/cats/preview", Quota: 240, Fn: "@preview", Status: 200, Args: []v2Arg{
		req("photo_id")}},
	"photo/like": {Op: "photo/like", Legacy: "/v1/cats/like", Quota: 120, Fn: "set_cat_like", Status: 200, Args: []v2Arg{
		req("photo_id"), req("liked")}},
	"photos": {Op: "photos", Legacy: "/v1/cats/photos", Quota: 12, Fn: "save_cat_photo", Status: 202, Large: true, Args: []v2Arg{
		opt("cat_id", ""), opt("cat_name", ""), req("image"), opt("caption", ""), opt("raw", false),
		opt("direct", false), opt("marks", nil), opt("unknown_cats", false), opt("sighting", nil)}},
	"submissions": {Op: "submissions", Legacy: "/v1/cats/submissions", Quota: 60, Fn: "my_submissions", Status: 200},
	"photo/cancel": {Op: "photo/cancel", Legacy: "/v1/cats/photo/cancel", Quota: 24, Fn: "cancel_submission", Status: 200, Args: []v2Arg{
		req("photo_id")}},
	"photo/tag": {Op: "photo/tag", Legacy: "/v1/cats/photo/tag", Quota: 40, Fn: "suggest_photo_tag", Status: 202, Args: []v2Arg{
		req("photo_id"), req("cat_id"), opt("mark", nil)}},
	"note": {Op: "note", Legacy: "/v1/cats/note", Quota: 30, Fn: "save_note_revision", Status: 202, Args: []v2Arg{
		req("cat_id"), opt("cat_name", ""), req("text")}},
	"appeals": {Op: "appeals", Legacy: "/v1/appeals", Quota: 24, Fn: "save_appeal", Status: 202, Args: []v2Arg{
		req("target_type"), req("target_id"), req("reason_type"), opt("detail", ""), opt("contact", ""),
		opt("suggest_name", ""), opt("suggest_status", ""), opt("cat_id", nil)}},
	"appeals/cancel": {Op: "appeals/cancel", Legacy: "/v1/appeals/cancel", Quota: 24, Fn: "cancel_appeal", Status: 200, Args: []v2Arg{
		req("ticket")}},
	"review/next": {Op: "review/next", Legacy: "/v1/review/next", Quota: 40, Fn: "next_review", Status: 200, Args: []v2Arg{
		req("kind"), opt("viewed", nil)}},
	"review/references": {Op: "review/references", Legacy: "/v1/reviews/references", Quota: 60, Fn: "review_references", Status: 200, Args: []v2Arg{
		req("task_id"), opt("offset", int64(0))}},
	"review/vote": {Op: "review/vote", Legacy: "/v1/review/vote", Quota: 120, Fn: "vote_review", Status: 200, Args: []v2Arg{
		req("task_id"), req("vote")}},
	"admin/cat": {Op: "admin/cat", Legacy: "/v1/admin/cat", Quota: 60, Fn: "admin_cat", Status: 200, Args: []v2Arg{
		req("action"), opt("cat_id", ""), opt("name", ""), opt("status", ""), opt("note", nil)}},
	"admin/photo/identities": {Op: "admin/photo/identities", Legacy: "/v1/admin/photo/identities", Quota: 40, Fn: "manage_photo_identities", Status: 200, Args: []v2Arg{
		req("photo_id"), opt("cat_ids", nil), opt("unknown_cats", false), opt("version", nil)}},
	"admin/photo/delete": {Op: "admin/photo/delete", Legacy: "/v1/cats/photo/delete", Quota: 60, Fn: "@delete", Status: 200, Args: []v2Arg{
		req("photo_id"), opt("cat_id", nil)}},
	"admin/cover": {Op: "admin/cover", Legacy: "/v1/admin/cover", Quota: 240, Fn: "save_cat_cover", Status: 200, Large: true, Args: []v2Arg{
		req("cat_id"), req("image")}},
}

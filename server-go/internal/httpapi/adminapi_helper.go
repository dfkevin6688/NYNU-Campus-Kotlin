package httpapi

import (
	"encoding/json"
	"os"
)

func adminReadJSONFile(path string) (any, bool) {
	raw, err := os.ReadFile(path)
	if err != nil || len(raw) > 262144 {
		return nil, false
	}
	var v any
	if json.Unmarshal(raw, &v) != nil {
		return nil, false
	}
	return v, true
}

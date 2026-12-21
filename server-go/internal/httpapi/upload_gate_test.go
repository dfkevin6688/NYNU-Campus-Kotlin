package httpapi

import (
	"errors"
	"testing"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/media"
)

func TestUploadGateRejectsWhenSaturated(t *testing.T) {
	s := &Server{uploadSem: make(chan struct{}, 2)}
	r1, ok := s.acquireUpload()
	if !ok {
		t.Fatal("first slot should succeed")
	}
	r2, ok := s.acquireUpload()
	if !ok {
		t.Fatal("second slot should succeed")
	}
	if r3, ok := s.acquireUpload(); ok || r3 != nil {
		t.Fatal("third slot should be rejected immediately")
	}
	r1()
	if _, ok := s.acquireUpload(); !ok {
		t.Fatal("slot should be reusable after release")
	}
	r2()
}

func TestMediaBusyMapsTo503(t *testing.T) {
	ae := mapV2Error("photos", media.ErrBusy)
	if ae == nil || ae.Status != 503 || ae.Code != "temporarily_unavailable" || ae.Reason != "media_busy" {
		t.Fatalf("unexpected error mapping: %+v", ae)
	}
	var target *apierr.Error
	if !errors.As(error(ae), &target) {
		t.Fatal("not an apierr.Error")
	}
}

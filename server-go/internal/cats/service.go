// Package cats implements the Mimi (猫咪档案) domain: device identity,
// catalog, albums, uploads, votes, likes, public review, appeals and notes.
//
// Every write runs in a single BEGIN IMMEDIATE transaction owned by
// database.DB.Write, so multi-step invariants (vote limits, review quorum,
// identity transfer) are atomic without ad-hoc locking.
package cats

import (
	"context"
	"database/sql"
	"errors"
	"sync"
	"time"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
	"nynu-campus/server-go/internal/auth"
	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/media"
)

// IdentityMigrationProtocol is the only accepted legacy identity protocol.
const IdentityMigrationProtocol = "preserve_history_v1"

// ownedTables lists tables whose device_hash column moves during identity transfer.
var ownedTables = []string{
	"cat_photos", "cat_photo_tags", "cat_photo_likes", "cat_votes",
	"review_votes", "cat_note_revisions", "appeals", "suggestions",
}

// Device is the authenticated installation record.
type Device struct {
	Hash   string
	Code   string
	Role   string
	Status string
}

// Service is the Mimi domain service.
type Service struct {
	DB    *database.DB
	Media *media.Store

	now func() time.Time

	catMu      sync.Mutex
	catVersion string
	catRev     int64
	catItems   []catalogItem
	catIDs     map[string]struct{}

	galMu    sync.Mutex
	galCache map[string]*gallerySnapshot
	galOrder []string

	sightMu    sync.Mutex
	sightCache map[string]sightingCacheEntry

	cleanupMu        sync.Mutex
	cleanupTimer     *time.Timer
	cleanupBackoff   time.Duration
	cleanupRunning   bool
	cleanupRequested bool
	cleanupWG        sync.WaitGroup
	closed           bool
}

// NewService builds the Mimi service.
func NewService(db *database.DB, store *media.Store) *Service {
	return &Service{
		DB:         db,
		Media:      store,
		now:        time.Now,
		galCache:   map[string]*gallerySnapshot{},
		sightCache: map[string]sightingCacheEntry{},
	}
}

func (s *Service) isoNow() string { return apputil.Now().Format("2006-01-02T15:04:05-07:00") }

// ---------------------------------------------------------------------------
// Device registration & identity migration
// ---------------------------------------------------------------------------

// RegisterDeviceTx mirrors campus_service.register_device inside an existing
// write transaction. token must already be a string (validated by caller);
// invalid formats yield Invalid("device").
func (s *Service) RegisterDeviceTx(ctx context.Context, tx *sql.Tx, token, requestedCode, legacyToken, clientPackage, clientChannel string) (Device, error) {
	if !auth.ValidToken(token) {
		return Device{}, apierr.InvalidRequest("device")
	}
	if !auth.ValidClientPackage(clientPackage) {
		clientPackage = ""
	}
	if !auth.ValidClientChannel(clientChannel) {
		clientChannel = ""
	}
	digest := auth.DeviceHash(token)
	now := apputil.Now().Unix()

	lookup := func() (Device, int64, bool, error) {
		var d Device
		var epoch sql.NullInt64
		err := tx.QueryRowContext(ctx,
			"SELECT device_code,role,status,last_seen_epoch FROM devices WHERE device_hash=?", digest).
			Scan(&d.Code, &d.Role, &d.Status, &epoch)
		if errors.Is(err, sql.ErrNoRows) {
			return Device{}, 0, false, nil
		}
		if err != nil {
			return Device{}, 0, false, err
		}
		d.Hash = digest
		return d, epoch.Int64, true, nil
	}

	row, epoch, found, err := lookup()
	if err != nil {
		return Device{}, err
	}
	if found && (row.Status != "active" || now-epoch < 600) {
		retired, err := isRetired(ctx, tx, digest)
		if err != nil {
			return Device{}, err
		}
		if retired {
			return Device{Hash: digest, Code: "", Role: "user", Status: "blocked"}, nil
		}
		return row, nil
	}

	// A retired credential cannot be issued a second device or used for a downgrade.
	retired, err := isRetired(ctx, tx, digest)
	if err != nil {
		return Device{}, err
	}
	if retired {
		return Device{Hash: digest, Code: "", Role: "user", Status: "blocked"}, nil
	}

	row, epoch, found, err = lookup()
	if err != nil {
		return Device{}, err
	}
	if found {
		if row.Status == "active" && now-epoch >= 600 {
			if _, err := tx.ExecContext(ctx,
				"UPDATE devices SET last_seen=?,last_seen_epoch=?,"+
					"client_package=CASE WHEN ?<>'' THEN ? ELSE client_package END,"+
					"client_channel=CASE WHEN ?<>'' THEN ? ELSE client_channel END WHERE device_hash=?",
				s.isoNow(), now, clientPackage, clientPackage, clientChannel, clientChannel, digest); err != nil {
				return Device{}, err
			}
		}
		return row, nil
	}

	// Legacy v1 path: move an untouched old identity to the new token.
	if legacyToken != "" && legacyToken != token {
		oldDigest := auth.DeviceHash(legacyToken)
		protected, err := isProtected(ctx, tx, oldDigest)
		if err != nil {
			return Device{}, err
		}
		if protected {
			return Device{Hash: digest, Code: "", Role: "user", Status: "blocked"}, nil
		}
		var old Device
		err = tx.QueryRowContext(ctx, "SELECT device_code,role,status FROM devices WHERE device_hash=?", oldDigest).
			Scan(&old.Code, &old.Role, &old.Status)
		if err == nil {
			_, uerr := tx.ExecContext(ctx,
				"UPDATE devices SET device_hash=?,last_seen=?,last_seen_epoch=?,"+
					"client_package=CASE WHEN ?<>'' THEN ? ELSE client_package END,"+
					"client_channel=CASE WHEN ?<>'' THEN ? ELSE client_channel END WHERE device_hash=?",
				digest, s.isoNow(), now, clientPackage, clientPackage, clientChannel, clientChannel, oldDigest)
			if uerr == nil {
				old.Hash = digest
				return old, nil
			}
			if !isUniqueViolation(uerr) {
				return Device{}, uerr
			}
		} else if !errors.Is(err, sql.ErrNoRows) {
			return Device{}, err
		}
	}

	code := requestedCode
	if !auth.DeviceCode.MatchString(code) {
		code = apputil.NewDeviceCode()
	}
	for i := 0; i < 8; i++ {
		var one int
		err := tx.QueryRowContext(ctx, "SELECT 1 FROM devices WHERE device_code=?", code).Scan(&one)
		if errors.Is(err, sql.ErrNoRows) {
			break
		}
		if err != nil {
			return Device{}, err
		}
		if i == 7 {
			return Device{}, apierr.InvalidRequest("device code")
		}
		code = apputil.NewDeviceCode()
	}
	stamp := s.isoNow()
	if _, err := tx.ExecContext(ctx,
		"INSERT INTO devices(device_hash,device_code,role,status,first_seen,last_seen,last_seen_epoch,client_package,client_channel) "+
			"VALUES (?,?,?,?,?,?,?,?,?)",
		digest, code, "user", "active", stamp, stamp, now, clientPackage, clientChannel); err != nil {
		return Device{}, err
	}
	return Device{Hash: digest, Code: code, Role: "user", Status: "active"}, nil
}

// RegisterDevice runs RegisterDeviceTx in its own write transaction (used by v1 /v1/device).
func (s *Service) RegisterDevice(ctx context.Context, token, requestedCode, legacyToken, clientPackage, clientChannel string) (Device, error) {
	var dev Device
	err := s.DB.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		dev, err = s.RegisterDeviceTx(ctx, tx, token, requestedCode, legacyToken, clientPackage, clientChannel)
		return err
	})
	return dev, err
}

// TransferIdentity mirrors mimi_identity_migration.transfer inside a write tx.
func (s *Service) TransferIdentity(ctx context.Context, tx *sql.Tx, legacyHash, canonicalHash, requestedCode string) (Device, error) {
	conflict := func() error {
		return apierr.Conflict("identity_migration_conflict", "identity_migration_conflict", "无法安全迁移设备记录")
	}
	forbidden := func() error {
		return apierr.Forbidden("device blocked")
	}
	deviceOf := func(hash string) (Device, error) {
		var d Device
		err := tx.QueryRowContext(ctx, "SELECT device_code,role,status FROM devices WHERE device_hash=?", hash).
			Scan(&d.Code, &d.Role, &d.Status)
		if errors.Is(err, sql.ErrNoRows) {
			return Device{}, sql.ErrNoRows
		}
		if err != nil {
			return Device{}, err
		}
		d.Hash = hash
		return d, nil
	}

	if legacyHash == canonicalHash {
		return Device{}, conflict()
	}
	var receiptCanonical, receiptCode string
	err := tx.QueryRowContext(ctx,
		"SELECT canonical_hash,device_code FROM identity_migrations WHERE legacy_hash=?", legacyHash).
		Scan(&receiptCanonical, &receiptCode)
	if err == nil {
		if receiptCanonical != canonicalHash || (requestedCode != "" && requestedCode != receiptCode) {
			return Device{}, conflict()
		}
		row, derr := deviceOf(canonicalHash)
		if derr != nil || row.Code != receiptCode {
			if derr == nil || errors.Is(derr, sql.ErrNoRows) {
				return Device{}, conflict()
			}
			return Device{}, derr
		}
		if row.Status != "active" {
			return Device{}, forbidden()
		}
		return row, nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return Device{}, err
	}

	// Only an explicitly approved exact pair may start a new migration.
	var permitted int
	err = tx.QueryRowContext(ctx,
		`SELECT 1 FROM identity_policy AS p JOIN identity_canary AS c ON p.id=c.id
		 WHERE p.id=1 AND p.accept_new=1 AND c.legacy_hash=? AND c.canonical_hash=?
		   AND c.expires_epoch > CAST(strftime('%s','now') AS INTEGER)`,
		legacyHash, canonicalHash).Scan(&permitted)
	if errors.Is(err, sql.ErrNoRows) {
		return Device{}, apierr.New(503, "identity_migration_paused", "identity_migration_paused", "设备历史迁移暂时暂停")
	}
	if err != nil {
		return Device{}, err
	}

	old, err := deviceOf(legacyHash)
	if errors.Is(err, sql.ErrNoRows) {
		return Device{}, apierr.New(404, "legacy_identity_not_found", "legacy_identity_not_found", "没有可迁移的旧设备记录")
	}
	if err != nil {
		return Device{}, err
	}
	if old.Status != "active" {
		return Device{}, forbidden()
	}
	if requestedCode != "" && requestedCode != old.Code {
		return Device{}, conflict()
	}
	protLegacy, err := isProtected(ctx, tx, legacyHash)
	if err != nil {
		return Device{}, err
	}
	protCanonical, err := isProtected(ctx, tx, canonicalHash)
	if err != nil {
		return Device{}, err
	}
	_, canonicalErr := deviceOf(canonicalHash)
	canonicalExists := canonicalErr == nil
	if canonicalErr != nil && !errors.Is(canonicalErr, sql.ErrNoRows) {
		return Device{}, canonicalErr
	}
	if protLegacy || protCanonical || canonicalExists {
		return Device{}, conflict()
	}

	// An unregistered destination can still own detached history.
	for _, table := range ownedTables {
		var one int
		err := tx.QueryRowContext(ctx, "SELECT 1 FROM "+table+" WHERE device_hash=? LIMIT 1", canonicalHash).Scan(&one)
		if err == nil {
			return Device{}, conflict()
		}
		if !errors.Is(err, sql.ErrNoRows) {
			return Device{}, err
		}
	}

	stamp := s.isoNow()
	epoch := apputil.Now().Unix()
	for _, table := range ownedTables {
		if _, err := tx.ExecContext(ctx, "UPDATE "+table+" SET device_hash=? WHERE device_hash=?", canonicalHash, legacyHash); err != nil {
			return Device{}, err
		}
	}
	if _, err := tx.ExecContext(ctx,
		"UPDATE devices SET device_hash=?, last_seen=?, last_seen_epoch=? WHERE device_hash=?",
		canonicalHash, stamp, epoch, legacyHash); err != nil {
		return Device{}, err
	}
	if _, err := tx.ExecContext(ctx,
		"INSERT INTO identity_migrations(legacy_hash,canonical_hash,device_code,migrated_at) VALUES (?,?,?,?)",
		legacyHash, canonicalHash, old.Code, stamp); err != nil {
		return Device{}, err
	}
	old.Hash = canonicalHash
	return old, nil
}

func isRetired(ctx context.Context, tx *sql.Tx, digest string) (bool, error) {
	var one int
	err := tx.QueryRowContext(ctx, "SELECT 1 FROM identity_migrations WHERE legacy_hash=?", digest).Scan(&one)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	return true, nil
}

func isProtected(ctx context.Context, tx *sql.Tx, digest string) (bool, error) {
	retired, err := isRetired(ctx, tx, digest)
	if err != nil || retired {
		return retired, err
	}
	var one int
	err = tx.QueryRowContext(ctx, "SELECT 1 FROM identity_migrations WHERE canonical_hash=?", digest).Scan(&one)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	return true, nil
}

func lockWrite(ctx context.Context, tx *sql.Tx, digest string) error {
	retired, err := isRetired(ctx, tx, digest)
	if err != nil {
		return err
	}
	if retired {
		return apierr.Forbidden("device blocked")
	}
	return nil
}

// AuthReadDevice is the fast path for read endpoints: it returns the device
// without taking the write lock when it is active and was seen recently.
// Otherwise it falls back to RegisterDeviceTx in a short write transaction.
func (s *Service) AuthReadDevice(ctx context.Context, token, clientPackage, clientChannel string) (Device, error) {
	if !auth.ValidToken(token) {
		return Device{}, apierr.InvalidRequest("device")
	}
	digest := auth.DeviceHash(token)
	var d Device
	var epoch sql.NullInt64
	err := s.DB.Read(ctx, func(ctx context.Context, tx *sql.Tx) error {
		err := tx.QueryRowContext(ctx,
			"SELECT device_code,role,status,last_seen_epoch FROM devices WHERE device_hash=?", digest).
			Scan(&d.Code, &d.Role, &d.Status, &epoch)
		return err
	})
	if err == nil {
		d.Hash = digest
		now := apputil.Now().Unix()
		if d.Status == "active" && now-epoch.Int64 < 600 {
			return d, nil
		}
	}
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return Device{}, err
	}
	return s.RegisterDevice(ctx, token, "", "", clientPackage, clientChannel)
}

func isUniqueViolation(err error) bool {
	return database.IsUniqueViolation(err)
}

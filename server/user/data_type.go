package user

import (
	"fmd-server/metrics"
	"fmt"
	"slices"

	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/promauto"
	"github.com/rs/zerolog/log"
	"gorm.io/gorm"
)

type DataType uint8

const (
	DataTypeCommand  DataType = 0
	DataTypeLocation DataType = 1
	DataTypePicture  DataType = 2
	DataTypeStatus   DataType = 3
)

func ParseDataType(s string) (DataType, error) {
	switch s {
	case "command":
		return DataTypeCommand, nil
	case "location":
		return DataTypeLocation, nil
	case "picture":
		return DataTypePicture, nil
	case "status":
		return DataTypeStatus, nil
	default:
		return 0, fmt.Errorf("unknown data type %s", s)
	}
}

func getDataMetric(typ DataType) prometheus.Gauge {
	switch typ {
	case DataTypeCommand:
		return metrics.PendingCommands
	case DataTypeLocation:
		return metrics.Locations
	case DataTypePicture:
		return metrics.Pictures
	case DataTypeStatus:
		return metrics.Statuses
	default:
		log.Warn().Int("type", int(typ)).Msg("unhandled data type for metrics")
		return promauto.NewGauge(prometheus.GaugeOpts{
			Name: "fmd_dummy_metric",
			Help: "Dummy metric to avoid returning nil",
		})
	}
}

func (u *UserRepository) getNumToKeep(typ DataType) int {
	switch typ {
	case DataTypeCommand:
		return KEEP_ALL
	case DataTypeLocation, DataTypeStatus:
		return u.maxSavedLoc
	case DataTypePicture:
		return u.maxSavedPic
	default:
		log.Warn().Int("type", int(typ)).Msg("unhandled data type for numToKeep")
		return KEEP_ALL
	}
}

// ----------
// Access wrapper to the DataV2 table, to ensure that all accesses are scoped to a data type
// ----------

type TypedStore struct {
	db     *gorm.DB
	userId uint64 // the database ID, not the username!!
	typ    DataType
}

func (db *FMDDB) GetTypedStore(userId uint64, typ DataType) TypedStore {
	return TypedStore{db: db.DB, userId: userId, typ: typ}
}

func (s TypedStore) scope() *gorm.DB {
	// This must be freshly called for each query to ensure the condition is re-added.
	return s.db.Where("user_id = ? AND type = ?", s.userId, s.typ)
}

// Query returns the items that are newer than since, oldest first.
// If limit > 0, only the newest limit items are returned.
//
// The order is when the items were made, not when they arrived: uploads can overtake each other.
func (s TypedStore) Query(since uint64, limit int) ([]DataV2, error) {
	q := s.scope()
	if since > 0 {
		q = q.Where("unix_millis > ?", since)
	}
	if limit <= 0 {
		var items []DataV2
		err := q.Order("unix_millis ASC, id ASC").Find(&items).Error
		return items, err
	}
	var items []DataV2
	err := q.Order("unix_millis DESC, id DESC").Limit(limit).Find(&items).Error
	slices.Reverse(items)
	return items, err
}

func (s TypedStore) DeleteOlderThan(unixMillis uint64) (int64, error) {
	res := s.scope().Where("unix_millis < ?", unixMillis).Delete(&DataV2{})
	return res.RowsAffected, res.Error
}

func (s TypedStore) DeleteAll() (int64, error) {
	res := s.scope().Delete(&DataV2{})
	return res.RowsAffected, res.Error
}

func (s TypedStore) DeleteByClientItemId(itemId []byte) (int64, error) {
	res := s.scope().Where("client_item_id = ?", itemId).Delete(&DataV2{})
	return res.RowsAffected, res.Error
}

const KEEP_ALL = 0

func (s TypedStore) Prune(numToKeep int) (int64, error) {
	if numToKeep == KEEP_ALL {
		return 0, nil // keep all
	}

	// The newest item that is too many. Everything up to and including it gets deleted.
	// This stays fast with a long history, unlike "id NOT IN (all items to keep)".
	firstExcess := s.scope().Model(&DataV2{}).
		Order("id DESC").
		Offset(numToKeep).
		Limit(1).
		Select("id")
	res := s.scope().Where("id <= (?)", firstExcess).Delete(&DataV2{})
	return res.RowsAffected, res.Error
}

// Create new entries in the DB.
//
// Note: callers must ensure that userId and typ are correctly set on all items!
func (s TypedStore) Create(items *[]DataV2) (int64, error) {
	res := s.db.Create(items) // no need to scope creates
	return res.RowsAffected, res.Error
}

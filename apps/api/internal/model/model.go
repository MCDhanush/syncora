package model

import "time"

type Room struct {
	ID          string     `bson:"_id" json:"id"`
	Name        string     `bson:"name" json:"name"`
	ActiveName  string     `bson:"activeName,omitempty" json:"-"`
	InviteHash  string     `bson:"inviteHash" json:"-"`
	HostID      string     `bson:"hostId" json:"hostId"`
	Locked      bool       `bson:"locked" json:"locked"`
	PresenterID string     `bson:"presenterId,omitempty" json:"presenterId,omitempty"`
	BlockedIDs  []string   `bson:"blockedIds,omitempty" json:"-"`
	EndedAt     *time.Time `bson:"endedAt,omitempty" json:"endedAt,omitempty"`
	CreatedAt   time.Time  `bson:"createdAt" json:"createdAt"`
	ExpiresAt   time.Time  `bson:"expiresAt" json:"expiresAt"`
}

type Claims struct {
	RoomID        string `json:"roomId"`
	ParticipantID string `json:"participantId"`
	DisplayName   string `json:"displayName"`
	Role          string `json:"role"`
}

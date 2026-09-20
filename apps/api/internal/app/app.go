package app

import (
	"context"
	"crypto/subtle"
	"errors"
	"fmt"
	"net/http"
	"strings"
	"time"

	"github.com/MCDhanush/syncora/apps/api/internal/config"
	"github.com/MCDhanush/syncora/apps/api/internal/model"
	"github.com/MCDhanush/syncora/apps/api/internal/security"
	"github.com/gin-contrib/cors"
	"github.com/gin-gonic/gin"
	"github.com/google/uuid"
	"github.com/livekit/protocol/auth"
	"go.mongodb.org/mongo-driver/bson"
	"go.mongodb.org/mongo-driver/mongo"
	"go.mongodb.org/mongo-driver/mongo/options"
)

type App struct {
	cfg                         config.Config
	mongo                       *mongo.Client
	rooms, presence, rateLimits *mongo.Collection
	router                      *gin.Engine
}
type authKey struct{}

func New(ctx context.Context, cfg config.Config) (*App, error) {
	m, err := mongo.Connect(ctx, options.Client().ApplyURI(cfg.MongoURI))
	if err != nil {
		return nil, err
	}
	if err = m.Ping(ctx, nil); err != nil {
		return nil, fmt.Errorf("mongodb: %w", err)
	}
	db := m.Database(cfg.MongoDatabase)
	a := &App{cfg: cfg, mongo: m, rooms: db.Collection("rooms"), presence: db.Collection("presence"), rateLimits: db.Collection("rate_limits")}
	_, _ = a.rooms.Indexes().CreateOne(ctx, mongo.IndexModel{Keys: bson.D{{Key: "expiresAt", Value: 1}}, Options: options.Index().SetExpireAfterSeconds(0)})
	_, _ = a.rooms.Indexes().CreateOne(ctx, mongo.IndexModel{Keys: bson.D{{Key: "activeName", Value: 1}}, Options: options.Index().SetUnique(true).SetSparse(true)})
	_, _ = a.presence.Indexes().CreateOne(ctx, mongo.IndexModel{Keys: bson.D{{Key: "expiresAt", Value: 1}}, Options: options.Index().SetExpireAfterSeconds(0)})
	_, _ = a.presence.Indexes().CreateOne(ctx, mongo.IndexModel{Keys: bson.D{{Key: "roomId", Value: 1}, {Key: "lastSeenAt", Value: 1}}})
	_, _ = a.rateLimits.Indexes().CreateOne(ctx, mongo.IndexModel{Keys: bson.D{{Key: "expiresAt", Value: 1}}, Options: options.Index().SetExpireAfterSeconds(0)})
	a.router = a.routes()
	return a, nil
}

func (a *App) Close(ctx context.Context) { _ = a.mongo.Disconnect(ctx) }
func (a *App) Router() http.Handler      { return a.router }

func (a *App) routes() *gin.Engine {
	if a.cfg.Environment == "production" {
		gin.SetMode(gin.ReleaseMode)
	}
	r := gin.New()
	r.Use(gin.Recovery(), requestID(), cors.New(cors.Config{AllowOrigins: []string{a.cfg.WebURL}, AllowMethods: []string{"GET", "POST", "PATCH", "DELETE", "OPTIONS"}, AllowHeaders: []string{"Authorization", "Content-Type", "X-Invite-Token"}, MaxAge: 12 * time.Hour}))
	r.GET("/health", func(c *gin.Context) { c.JSON(200, gin.H{"status": "ok"}) })
	v1 := r.Group("/v1")
	v1.POST("/rooms", a.rateLimit("create", 10, time.Hour), a.createRoom)
	v1.POST("/rooms/:id/join", a.rateLimit("join", 30, time.Minute), a.joinRoom)
	secured := v1.Group("")
	secured.Use(a.authenticate())
	secured.GET("/rooms/:id", a.getRoom)
	secured.POST("/rooms/:id/heartbeat", a.heartbeat)
	secured.POST("/rooms/:id/lock", a.hostOnly(), a.lockRoom)
	secured.POST("/rooms/:id/end", a.hostOnly(), a.endRoom)
	secured.POST("/rooms/:id/presenter/claim", a.claimPresenter)
	secured.POST("/rooms/:id/presenter/release", a.releasePresenter)
	secured.POST("/rooms/:id/participants/:participantId/remove", a.hostOnly(), a.removeParticipant)
	secured.POST("/rooms/:id/livekit-token", a.liveKitToken)
	return r
}

type roomInput struct {
	Name        string `json:"name"`
	DisplayName string `json:"displayName"`
}
type joinInput struct {
	DisplayName string `json:"displayName"`
	InviteToken string `json:"inviteToken"`
}

func cleanName(s string, max int) string {
	s = strings.Join(strings.Fields(strings.TrimSpace(s)), " ")
	if len([]rune(s)) > max {
		return ""
	}
	return s
}

func (a *App) createRoom(c *gin.Context) {
	var in roomInput
	if err := c.ShouldBindJSON(&in); err != nil {
		problem(c, 400, "Invalid request", "Enter a room and display name.")
		return
	}
	in.Name, in.DisplayName = cleanName(in.Name, 60), cleanName(in.DisplayName, 40)
	if in.Name == "" || in.DisplayName == "" {
		problem(c, 422, "Invalid names", "Names must be between 1 and 60 characters.")
		return
	}
	activeName := strings.ToLower(in.Name)
	// A browser or network crash can prevent the host's final leave request.
	// Reclaim a name when that room's host has stopped sending heartbeats.
	var existing model.Room
	if err := a.rooms.FindOne(c, bson.M{"activeName": activeName}).Decode(&existing); err == nil {
		activeHost, countErr := a.presence.CountDocuments(c, bson.M{"roomId": existing.ID, "participantId": existing.HostID, "lastSeenAt": bson.M{"$gt": time.Now().Add(-45 * time.Second)}})
		if countErr == nil && activeHost == 0 {
			now := time.Now().UTC()
			_, _ = a.rooms.UpdateOne(c, bson.M{"_id": existing.ID, "activeName": activeName}, bson.M{"$set": bson.M{"endedAt": now}, "$unset": bson.M{"activeName": "", "presenterId": ""}})
		}
	}
	invite, err := security.RandomToken(24)
	if err != nil {
		problem(c, 500, "Unable to create room", "")
		return
	}
	now := time.Now().UTC()
	room := model.Room{ID: shortID(), Name: in.Name, ActiveName: activeName, InviteHash: security.HashInvite(invite, a.cfg.InvitePepper), HostID: uuid.NewString(), CreatedAt: now, ExpiresAt: now.Add(a.cfg.RoomTTL)}
	if _, err = a.rooms.InsertOne(c, room); err != nil {
		if mongo.IsDuplicateKeyError(err) {
			problem(c, 409, "Room name already live", "Choose another name or wait until the existing room ends.")
			return
		}
		problem(c, 500, "Unable to create room", "")
		return
	}
	a.respondWithSession(c, room, room.HostID, in.DisplayName, "host", invite)
}

func (a *App) joinRoom(c *gin.Context) {
	var in joinInput
	if err := c.ShouldBindJSON(&in); err != nil {
		problem(c, 400, "Invalid request", "")
		return
	}
	in.DisplayName = cleanName(in.DisplayName, 40)
	if in.DisplayName == "" || in.InviteToken == "" {
		problem(c, 422, "Name and invitation are required", "")
		return
	}
	room, err := a.findRoom(c, c.Param("id"))
	if err != nil {
		problem(c, 404, "Room not found", "The invitation may have expired.")
		return
	}
	if room.EndedAt != nil {
		problem(c, 410, "Room ended", "The host ended this room.")
		return
	}
	if room.Locked {
		problem(c, 423, "Room locked", "The host is not accepting new participants.")
		return
	}
	hash := security.HashInvite(in.InviteToken, a.cfg.InvitePepper)
	if subtle.ConstantTimeCompare([]byte(hash), []byte(room.InviteHash)) != 1 {
		problem(c, 403, "Invalid invitation", "")
		return
	}
	count, err := a.presence.CountDocuments(c, bson.M{"roomId": room.ID, "lastSeenAt": bson.M{"$gt": time.Now().Add(-2 * time.Minute)}})
	if err != nil {
		problem(c, 503, "Presence unavailable", "")
		return
	}
	if count >= int64(a.cfg.MaxParticipants) {
		problem(c, 409, "Room is full", "")
		return
	}
	a.respondWithSession(c, room, uuid.NewString(), in.DisplayName, "guest", in.InviteToken)
}

func (a *App) respondWithSession(c *gin.Context, room model.Room, participantID, displayName, role, invite string) {
	claims := model.Claims{RoomID: room.ID, ParticipantID: participantID, DisplayName: displayName, Role: role}
	session, err := security.SignSession(a.cfg.JWTSecret, claims, a.cfg.RoomTTL)
	if err != nil {
		problem(c, 500, "Unable to start session", "")
		return
	}
	_ = a.touchParticipant(c, claims)
	lk, err := a.makeLiveKitToken(claims)
	if err != nil {
		problem(c, 500, "Unable to create media token", "")
		return
	}
	c.JSON(201, gin.H{"room": publicRoom(room), "inviteToken": invite, "sessionToken": session, "participant": gin.H{"id": participantID, "displayName": displayName, "role": role}, "livekit": gin.H{"url": a.cfg.LiveKitURL, "token": lk}, "mqtt": gin.H{"url": a.cfg.MQTTWebSocketURL, "username": a.cfg.MQTTUsername, "password": a.cfg.MQTTPassword, "topicPrefix": "rooms/" + room.ID}})
}

func (a *App) getRoom(c *gin.Context) {
	room, err := a.authorizedRoom(c)
	if err != nil {
		return
	}
	c.JSON(200, gin.H{"room": publicRoom(room)})
}
func (a *App) heartbeat(c *gin.Context) {
	room, err := a.authorizedRoom(c)
	if err != nil {
		return
	}
	if room.EndedAt != nil {
		problem(c, 410, "Room ended", "The host ended this room.")
		return
	}
	claims := mustClaims(c)
	if contains(room.BlockedIDs, claims.ParticipantID) {
		problem(c, 403, "Removed from room", "The host removed you from this room.")
		return
	}
	if err := a.touchParticipant(c, claims); err != nil {
		problem(c, 503, "Presence unavailable", "")
		return
	}
	c.Status(204)
}
func (a *App) lockRoom(c *gin.Context) {
	var in struct {
		Locked bool `json:"locked"`
	}
	if c.ShouldBindJSON(&in) != nil {
		problem(c, 400, "Invalid request", "")
		return
	}
	room, err := a.authorizedRoom(c)
	if err != nil {
		return
	}
	_, err = a.rooms.UpdateByID(c, room.ID, bson.M{"$set": bson.M{"locked": in.Locked}})
	if err != nil {
		problem(c, 500, "Update failed", "")
		return
	}
	c.JSON(200, gin.H{"locked": in.Locked})
}
func (a *App) endRoom(c *gin.Context) {
	room, err := a.authorizedRoom(c)
	if err != nil {
		return
	}
	now := time.Now().UTC()
	_, err = a.rooms.UpdateByID(c, room.ID, bson.M{"$set": bson.M{"endedAt": now}, "$unset": bson.M{"activeName": "", "presenterId": ""}})
	if err != nil {
		problem(c, 500, "Update failed", "")
		return
	}
	_, _ = a.presence.DeleteMany(c, bson.M{"roomId": room.ID})
	c.Status(204)
}
func (a *App) claimPresenter(c *gin.Context) {
	room, err := a.authorizedRoom(c)
	if err != nil {
		return
	}
	claims := mustClaims(c)
	filter := bson.M{"_id": room.ID, "$or": bson.A{bson.M{"presenterId": ""}, bson.M{"presenterId": bson.M{"$exists": false}}, bson.M{"presenterId": claims.ParticipantID}}}
	result, err := a.rooms.UpdateOne(c, filter, bson.M{"$set": bson.M{"presenterId": claims.ParticipantID}})
	if err != nil {
		problem(c, 500, "Unable to start presenting", "")
		return
	}
	if result.MatchedCount == 0 {
		problem(c, 409, "Someone is already presenting", "Wait until the current presenter stops.")
		return
	}
	c.JSON(200, gin.H{"presenterId": claims.ParticipantID})
}
func (a *App) releasePresenter(c *gin.Context) {
	room, err := a.authorizedRoom(c)
	if err != nil {
		return
	}
	claims := mustClaims(c)
	filter := bson.M{"_id": room.ID, "presenterId": claims.ParticipantID}
	if claims.Role == "host" {
		filter = bson.M{"_id": room.ID}
	}
	_, err = a.rooms.UpdateOne(c, filter, bson.M{"$unset": bson.M{"presenterId": ""}})
	if err != nil {
		problem(c, 500, "Unable to stop presenting", "")
		return
	}
	c.Status(204)
}
func (a *App) removeParticipant(c *gin.Context) {
	room, err := a.authorizedRoom(c)
	if err != nil {
		return
	}
	target := c.Param("participantId")
	if target == "" || target == room.HostID {
		problem(c, 422, "Participant cannot be removed", "")
		return
	}
	update := bson.M{"$addToSet": bson.M{"blockedIds": target}}
	if room.PresenterID == target {
		update["$unset"] = bson.M{"presenterId": ""}
	}
	_, err = a.rooms.UpdateByID(c, room.ID, update)
	if err != nil {
		problem(c, 500, "Unable to remove participant", "")
		return
	}
	_, _ = a.presence.DeleteOne(c, bson.M{"_id": room.ID + ":" + target})
	c.Status(204)
}
func (a *App) liveKitToken(c *gin.Context) {
	room, err := a.authorizedRoom(c)
	if err != nil {
		return
	}
	if room.EndedAt != nil {
		problem(c, 410, "Room ended", "")
		return
	}
	token, err := a.makeLiveKitToken(mustClaims(c))
	if err != nil {
		problem(c, 500, "Token failed", "")
		return
	}
	c.JSON(200, gin.H{"url": a.cfg.LiveKitURL, "token": token})
}

func (a *App) makeLiveKitToken(c model.Claims) (string, error) {
	return auth.NewAccessToken(a.cfg.LiveKitAPIKey, a.cfg.LiveKitAPISecret).SetIdentity(c.ParticipantID).SetName(c.DisplayName).SetValidFor(2 * time.Hour).SetVideoGrant(&auth.VideoGrant{RoomJoin: true, Room: c.RoomID}).ToJWT()
}
func (a *App) findRoom(ctx context.Context, id string) (model.Room, error) {
	var room model.Room
	err := a.rooms.FindOne(ctx, bson.M{"_id": id, "expiresAt": bson.M{"$gt": time.Now()}}).Decode(&room)
	return room, err
}
func (a *App) authorizedRoom(c *gin.Context) (model.Room, error) {
	claims := mustClaims(c)
	if claims.RoomID != c.Param("id") {
		problem(c, 403, "Forbidden", "")
		return model.Room{}, errors.New("forbidden")
	}
	room, err := a.findRoom(c, claims.RoomID)
	if err != nil {
		problem(c, 404, "Room not found", "")
	} else if contains(room.BlockedIDs, claims.ParticipantID) {
		problem(c, 403, "Removed from room", "The host removed you from this room.")
		return model.Room{}, errors.New("participant removed")
	}
	return room, err
}
func (a *App) touchParticipant(ctx context.Context, c model.Claims) error {
	now := time.Now().UTC()
	_, err := a.presence.UpdateByID(ctx, c.RoomID+":"+c.ParticipantID, bson.M{"$set": bson.M{"roomId": c.RoomID, "participantId": c.ParticipantID, "displayName": c.DisplayName, "lastSeenAt": now, "expiresAt": now.Add(3 * time.Minute)}}, options.Update().SetUpsert(true))
	return err
}
func publicRoom(r model.Room) gin.H {
	return gin.H{"id": r.ID, "name": r.Name, "locked": r.Locked, "presenterId": r.PresenterID, "createdAt": r.CreatedAt, "expiresAt": r.ExpiresAt, "ended": r.EndedAt != nil}
}
func contains(values []string, target string) bool {
	for _, value := range values {
		if value == target {
			return true
		}
	}
	return false
}
func shortID() string { return strings.ReplaceAll(uuid.NewString(), "-", "")[:12] }

func (a *App) authenticate() gin.HandlerFunc {
	return func(c *gin.Context) {
		raw := strings.TrimPrefix(c.GetHeader("Authorization"), "Bearer ")
		claims, err := security.ParseSession(a.cfg.JWTSecret, raw)
		if err != nil {
			problem(c, 401, "Unauthorized", "Join the room again.")
			c.Abort()
			return
		}
		c.Set("claims", claims)
		c.Next()
	}
}
func (a *App) hostOnly() gin.HandlerFunc {
	return func(c *gin.Context) {
		if mustClaims(c).Role != "host" {
			problem(c, 403, "Host access required", "")
			c.Abort()
			return
		}
		c.Next()
	}
}
func mustClaims(c *gin.Context) model.Claims { v, _ := c.Get("claims"); return v.(model.Claims) }
func (a *App) rateLimit(scope string, limit int, window time.Duration) gin.HandlerFunc {
	return func(c *gin.Context) {
		now := time.Now().UTC()
		bucket := now.Unix() / int64(window.Seconds())
		id := fmt.Sprintf("%s:%s:%d", scope, c.ClientIP(), bucket)
		var record struct {
			Count int64 `bson:"count"`
		}
		err := a.rateLimits.FindOneAndUpdate(c, bson.M{"_id": id}, bson.M{"$inc": bson.M{"count": 1}, "$setOnInsert": bson.M{"expiresAt": now.Add(window)}}, options.FindOneAndUpdate().SetUpsert(true).SetReturnDocument(options.After)).Decode(&record)
		if err == nil && record.Count > int64(limit) {
			problem(c, 429, "Too many requests", "Please wait and try again.")
			c.Abort()
			return
		}
		c.Next()
	}
}
func requestID() gin.HandlerFunc {
	return func(c *gin.Context) {
		id := c.GetHeader("X-Request-ID")
		if id == "" {
			id = uuid.NewString()
		}
		c.Header("X-Request-ID", id)
		c.Next()
	}
}
func problem(c *gin.Context, status int, title, detail string) {
	c.AbortWithStatusJSON(status, gin.H{"error": gin.H{"title": title, "detail": detail, "status": status}})
}

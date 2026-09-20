package config

import (
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/joho/godotenv"
)

type Config struct {
	Port, Environment, WebURL, MongoURI, MongoDatabase string
	JWTSecret, InvitePepper                            string
	LiveKitURL, LiveKitAPIKey, LiveKitAPISecret        string
	MQTTWebSocketURL, MQTTUsername, MQTTPassword       string
	RoomTTL                                            time.Duration
	MaxParticipants                                    int
}

func Load() (Config, error) {
	// Existing process variables take precedence; .env is for local development.
	_ = godotenv.Load()
	ttl, err := time.ParseDuration(value("ROOM_TTL", "12h"))
	if err != nil {
		return Config{}, fmt.Errorf("ROOM_TTL: %w", err)
	}
	max, err := strconv.Atoi(value("MAX_PARTICIPANTS", "25"))
	if err != nil {
		return Config{}, fmt.Errorf("MAX_PARTICIPANTS: %w", err)
	}
	c := Config{
		Port: value("API_PORT", "8080"), Environment: value("APP_ENV", "development"), WebURL: value("WEB_URL", "http://localhost:5173"),
		MongoURI: value("MONGODB_URI", "mongodb://localhost:27017"), MongoDatabase: value("MONGODB_DATABASE", "funwithvid"),
		JWTSecret: os.Getenv("JWT_SECRET"), InvitePepper: os.Getenv("INVITE_PEPPER"),
		LiveKitURL: value("LIVEKIT_URL", "ws://localhost:7880"), LiveKitAPIKey: os.Getenv("LIVEKIT_API_KEY"), LiveKitAPISecret: os.Getenv("LIVEKIT_API_SECRET"),
		MQTTWebSocketURL: value("MQTT_WEBSOCKET_URL", "ws://localhost:8000/mqtt"), MQTTUsername: os.Getenv("MQTT_USERNAME"), MQTTPassword: os.Getenv("MQTT_PASSWORD"),
		RoomTTL: ttl, MaxParticipants: max,
	}
	if len(c.JWTSecret) < 32 || len(c.InvitePepper) < 16 {
		return Config{}, fmt.Errorf("JWT_SECRET (32+ chars) and INVITE_PEPPER (16+ chars) are required")
	}
	if c.LiveKitAPIKey == "" || c.LiveKitAPISecret == "" {
		return Config{}, fmt.Errorf("LiveKit credentials are required")
	}
	return c, nil
}

func value(key, fallback string) string {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		return v
	}
	return fallback
}

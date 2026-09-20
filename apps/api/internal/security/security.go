package security

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"time"

	"github.com/funwithvid/funwithvid/apps/api/internal/model"
	"github.com/golang-jwt/jwt/v5"
)

func RandomToken(bytes int) (string, error) {
	b := make([]byte, bytes)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	return base64.RawURLEncoding.EncodeToString(b), nil
}
func HashInvite(token, pepper string) string {
	h := hmac.New(sha256.New, []byte(pepper))
	h.Write([]byte(token))
	return hex.EncodeToString(h.Sum(nil))
}
func EqualHash(a, b string) bool { return hmac.Equal([]byte(a), []byte(b)) }

func SignSession(secret string, c model.Claims, ttl time.Duration) (string, error) {
	now := time.Now()
	claims := jwt.MapClaims{"roomId": c.RoomID, "participantId": c.ParticipantID, "displayName": c.DisplayName, "role": c.Role, "iat": now.Unix(), "exp": now.Add(ttl).Unix(), "iss": "funwithvid"}
	return jwt.NewWithClaims(jwt.SigningMethodHS256, claims).SignedString([]byte(secret))
}

func ParseSession(secret, raw string) (model.Claims, error) {
	t, err := jwt.Parse(raw, func(token *jwt.Token) (any, error) {
		if token.Method != jwt.SigningMethodHS256 {
			return nil, fmt.Errorf("unexpected signing method")
		}
		return []byte(secret), nil
	}, jwt.WithIssuer("funwithvid"))
	if err != nil || !t.Valid {
		return model.Claims{}, fmt.Errorf("invalid session")
	}
	m, ok := t.Claims.(jwt.MapClaims)
	if !ok {
		return model.Claims{}, fmt.Errorf("invalid claims")
	}
	get := func(k string) string { v, _ := m[k].(string); return v }
	c := model.Claims{RoomID: get("roomId"), ParticipantID: get("participantId"), DisplayName: get("displayName"), Role: get("role")}
	if c.RoomID == "" || c.ParticipantID == "" {
		return model.Claims{}, fmt.Errorf("incomplete claims")
	}
	return c, nil
}

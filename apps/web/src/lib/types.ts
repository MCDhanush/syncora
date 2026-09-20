export type Room = { id: string; name: string; locked: boolean; ended: boolean; presenterId?: string; createdAt: string; expiresAt: string }

export type RoomEvent = { type: 'room.ended' | 'participant.removed' | 'presenter.changed'; participantId?: string; presenterId?: string; timestamp: string }
export type Participant = { id: string; displayName: string; role: 'host' | 'guest' }
export type Session = {
  room: Room
  inviteToken: string
  sessionToken: string
  participant: Participant
  livekit: { url: string; token: string }
  mqtt: { url: string; username: string; password: string; topicPrefix: string }
}
export type ChatMessage = { id: string; type: 'chat'; participantId: string; displayName: string; text: string; timestamp: string }

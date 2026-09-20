import mqtt, { type MqttClient } from 'mqtt'
import { useEffect, useRef, useState } from 'react'
import type { ChatMessage, RoomEvent, Session } from './types'

export function useRoomMqtt(session: Session) {
  const client = useRef<MqttClient | null>(null)
  const [messages, setMessages] = useState<ChatMessage[]>([])
  const [connected, setConnected] = useState(false)
  const [lastEvent, setLastEvent] = useState<RoomEvent | null>(null)
  const chatTopic = `${session.mqtt.topicPrefix}/chat`
  const eventTopic = `${session.mqtt.topicPrefix}/events`

  useEffect(() => {
    const c = mqtt.connect(session.mqtt.url, {
      username: session.mqtt.username, password: session.mqtt.password,
      clientId: `web_${session.participant.id}_${Math.random().toString(16).slice(2, 8)}`,
      clean: true, reconnectPeriod: 2000, connectTimeout: 10000,
      will: { topic: eventTopic, payload: JSON.stringify({ type: 'participant.left', participantId: session.participant.id, timestamp: new Date().toISOString() }), qos: 1, retain: false },
    })
    client.current = c
    c.on('connect', () => {
      setConnected(true); c.subscribe([chatTopic, eventTopic], { qos: 1 })
      c.publish(eventTopic, JSON.stringify({ type: 'participant.joined', participantId: session.participant.id, displayName: session.participant.displayName, timestamp: new Date().toISOString() }), { qos: 1 })
    })
    c.on('offline', () => setConnected(false)); c.on('close', () => setConnected(false))
    c.on('message', (topic, payload) => {
      try {
        if (topic === chatTopic) { const item = JSON.parse(payload.toString()) as ChatMessage; if (item.type === 'chat' && item.text) setMessages(old => [...old.slice(-99), item]); return }
        if (topic === eventTopic) { const event = JSON.parse(payload.toString()) as RoomEvent; if (['room.ended', 'participant.removed', 'presenter.changed'].includes(event.type)) setLastEvent(event) }
      } catch { /* ignore malformed broker messages */ }
    })
    return () => { c.publish(eventTopic, JSON.stringify({ type: 'participant.left', participantId: session.participant.id, timestamp: new Date().toISOString() }), { qos: 1 }); c.end() }
  }, [chatTopic, eventTopic, session])

  function send(text: string) {
    const value = text.trim().slice(0, 1000); if (!value || !client.current?.connected) return false
    const message: ChatMessage = { id: crypto.randomUUID(), type: 'chat', participantId: session.participant.id, displayName: session.participant.displayName, text: value, timestamp: new Date().toISOString() }
    client.current.publish(chatTopic, JSON.stringify(message), { qos: 1 }); return true
  }
  function publishEvent(event: Omit<RoomEvent, 'timestamp'>) { if (!client.current?.connected) return; client.current.publish(eventTopic, JSON.stringify({ ...event, timestamp: new Date().toISOString() }), { qos: 1 }) }
  return { messages, connected, send, publishEvent, lastEvent }
}

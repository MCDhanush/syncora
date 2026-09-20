package com.mcdhanush.syncora

import com.google.gson.Gson
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.MqttGlobalPublishFilter
import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish
import com.hivemq.client.mqtt.MqttWebSocketConfig
import java.net.URI
import java.time.Instant
import java.util.UUID

data class ChatMessage(val id:String,val type:String="chat",val participantId:String,val displayName:String,val text:String,val timestamp:String)

class RoomChatClient(
    private val session:SessionResponse,
    private val onConnection:(Boolean)->Unit,
    private val onMessage:(ChatMessage)->Unit,
) {
    private val gson=Gson();private var client:Mqtt3AsyncClient?=null
    private val chatTopic="${session.mqtt.topicPrefix}/chat"

    fun connect(){
        val uri=URI(session.mqtt.url);val secure=uri.scheme.equals("wss",true)
        val builder=MqttClient.builder().useMqttVersion3().identifier("android_${session.participant.id.take(12)}_${UUID.randomUUID().toString().take(6)}").serverHost(uri.host).serverPort(if(uri.port>0)uri.port else if(secure)443 else 80).automaticReconnectWithDefaultConfig()
        if(secure)builder.sslWithDefaultConfig()
        builder.webSocketConfig(MqttWebSocketConfig.builder().serverPath(uri.path.ifBlank{"/mqtt"}).subprotocol("mqtt").build())
        val mqtt=builder.buildAsync();client=mqtt
        mqtt.publishes(MqttGlobalPublishFilter.ALL){publish:Mqtt3Publish->if(publish.topic.toString()==chatTopic)runCatching{gson.fromJson(String(publish.payloadAsBytes,Charsets.UTF_8),ChatMessage::class.java)}.onSuccess{if(it.type=="chat"&&it.text.isNotBlank())onMessage(it)}}
        mqtt.connectWith().cleanSession(true).simpleAuth().username(session.mqtt.username).password(session.mqtt.password.toByteArray()).applySimpleAuth().send().thenCompose{mqtt.subscribeWith().topicFilter(chatTopic).qos(MqttQos.AT_LEAST_ONCE).send()}.thenRun{onConnection(true)}.exceptionally{onConnection(false);null}
    }

    fun send(text:String){val value=text.trim().take(1000);val mqtt=client?:return;if(value.isBlank()||!mqtt.state.isConnected)return;val message=ChatMessage(UUID.randomUUID().toString(),participantId=session.participant.id,displayName=session.participant.displayName,text=value,timestamp=Instant.now().toString());mqtt.publishWith().topic(chatTopic).qos(MqttQos.AT_LEAST_ONCE).payload(gson.toJson(message).toByteArray()).send()}
    fun close(){onConnection(false);client?.disconnect();client=null}
}

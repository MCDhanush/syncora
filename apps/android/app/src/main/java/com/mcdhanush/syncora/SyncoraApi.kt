package com.mcdhanush.syncora

import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path

data class CreateRoomRequest(val name: String, val displayName: String)
data class JoinRoomRequest(val displayName: String, val inviteToken: String)
data class RoomInfo(val id: String, val name: String, val locked: Boolean, val ended: Boolean)
data class ParticipantInfo(val id: String, val displayName: String, val role: String)
data class LiveKitCredentials(val url: String, val token: String)
data class MqttCredentials(val url: String, val username: String, val password: String, val topicPrefix: String)
data class SessionResponse(
    val room: RoomInfo,
    val inviteToken: String,
    val sessionToken: String,
    val participant: ParticipantInfo,
    val livekit: LiveKitCredentials,
    val mqtt: MqttCredentials,
)

interface SyncoraApi {
    @POST("rooms") suspend fun createRoom(@Body body: CreateRoomRequest): SessionResponse
    @POST("rooms/{id}/join") suspend fun joinRoom(@Path("id") id: String, @Body body: JoinRoomRequest): SessionResponse
    @POST("rooms/{id}/presenter/claim") suspend fun claimPresenter(@Path("id") id: String, @Header("Authorization") auth: String)
    @POST("rooms/{id}/presenter/release") suspend fun releasePresenter(@Path("id") id: String, @Header("Authorization") auth: String)
    @POST("rooms/{id}/end") suspend fun endRoom(@Path("id") id: String, @Header("Authorization") auth: String)
}

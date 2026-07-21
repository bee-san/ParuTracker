package app.parutracker.core.network

import app.parutracker.core.network.dto.EnrollmentExchangeRequestDto
import app.parutracker.core.network.dto.EnrollmentExchangeResponseDto
import app.parutracker.core.network.dto.ActivityCorrectionRequestDto
import app.parutracker.core.network.dto.CircleDto
import app.parutracker.core.network.dto.CircleListDto
import app.parutracker.core.network.dto.CircleMemberDto
import app.parutracker.core.network.dto.CircleMemberListDto
import app.parutracker.core.network.dto.CreateCircleRequestDto
import app.parutracker.core.network.dto.CreatedInvitationDto
import app.parutracker.core.network.dto.CreateExportRequestDto
import app.parutracker.core.network.dto.CreateInvitationRequestDto
import app.parutracker.core.network.dto.CreatePlaceRequestDto
import app.parutracker.core.network.dto.DeletionJobDto
import app.parutracker.core.network.dto.DeletionPreviewDto
import app.parutracker.core.network.dto.DeletionScopeDto
import app.parutracker.core.network.dto.DeviceListDto
import app.parutracker.core.network.dto.ExecuteDeletionRequestDto
import app.parutracker.core.network.dto.ExportJobDto
import app.parutracker.core.network.dto.InvitationDto
import app.parutracker.core.network.dto.InvitationListDto
import app.parutracker.core.network.dto.InvitationPreviewDto
import app.parutracker.core.network.dto.InvitationTokenRequestDto
import app.parutracker.core.network.dto.JoinCircleRequestDto
import app.parutracker.core.network.dto.LatestMembersResponseDto
import app.parutracker.core.network.dto.MeResponseDto
import app.parutracker.core.network.dto.PlaceDto
import app.parutracker.core.network.dto.PlaceListDto
import app.parutracker.core.network.dto.SampleBatchRequestDto
import app.parutracker.core.network.dto.SampleBatchResponseDto
import app.parutracker.core.network.dto.ServerInfoDto
import app.parutracker.core.network.dto.TimelineResponseDto
import app.parutracker.core.network.dto.TrackDetailDto
import app.parutracker.core.network.dto.TrackFeatureCollectionDto
import app.parutracker.core.network.dto.TrackListDto
import app.parutracker.core.network.dto.TrackSegmentDto
import app.parutracker.core.network.dto.UpdateCircleMemberRequestDto
import app.parutracker.core.network.dto.UpdateCircleRequestDto
import app.parutracker.core.network.dto.UpdateMeRequestDto
import app.parutracker.core.network.dto.UpdatePlaceRequestDto
import app.parutracker.core.network.dto.UpdateSharingRequestDto
import app.parutracker.core.network.dto.VisitDto
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.HTTP
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

interface EnrollmentApi {
    @GET("api/v1/server-info")
    suspend fun serverInfo(): Response<ServerInfoDto>

    @POST("api/v1/enrollments/exchange")
    suspend fun exchange(
        @Body request: EnrollmentExchangeRequestDto,
    ): Response<EnrollmentExchangeResponseDto>
}

interface SamplesApi {
    @Headers("Content-Encoding: gzip")
    @POST("api/v1/samples:batch")
    suspend fun upload(
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: SampleBatchRequestDto,
    ): Response<SampleBatchResponseDto>
}

interface AuthenticatedApi {
    @GET("api/v1/me")
    suspend fun me(): Response<MeResponseDto>

    @Headers("Content-Type: application/merge-patch+json")
    @PATCH("api/v1/me")
    suspend fun updateMe(@Body request: UpdateMeRequestDto): Response<MeResponseDto>

    @GET("api/v1/devices")
    suspend fun devices(): Response<DeviceListDto>

    @POST("api/v1/devices/{device_id}/revoke")
    suspend fun revokeDevice(
        @Path("device_id") deviceId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
    ): Response<Unit>

    @GET("api/v1/circles")
    suspend fun circles(
        @Query("cursor") cursor: String? = null,
        @Query("limit") limit: Int? = null,
    ): Response<CircleListDto>

    @POST("api/v1/circles")
    suspend fun createCircle(
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: CreateCircleRequestDto,
    ): Response<CircleDto>

    @GET("api/v1/circles/{circle_id}")
    suspend fun circle(@Path("circle_id") circleId: String): Response<CircleDto>

    @Headers("Content-Type: application/merge-patch+json")
    @PATCH("api/v1/circles/{circle_id}")
    suspend fun updateCircle(
        @Path("circle_id") circleId: String,
        @Body request: UpdateCircleRequestDto,
    ): Response<CircleDto>

    @DELETE("api/v1/circles/{circle_id}")
    suspend fun deleteCircle(
        @Path("circle_id") circleId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
    ): Response<Unit>

    @GET("api/v1/circles/{circle_id}/members")
    suspend fun circleMembers(
        @Path("circle_id") circleId: String,
        @Query("cursor") cursor: String? = null,
        @Query("limit") limit: Int? = null,
    ): Response<CircleMemberListDto>

    @Headers("Content-Type: application/merge-patch+json")
    @PATCH("api/v1/circles/{circle_id}/members/{user_id}")
    suspend fun updateCircleMember(
        @Path("circle_id") circleId: String,
        @Path("user_id") userId: String,
        @Body request: UpdateCircleMemberRequestDto,
    ): Response<CircleMemberDto>

    @DELETE("api/v1/circles/{circle_id}/members/{user_id}")
    suspend fun removeCircleMember(
        @Path("circle_id") circleId: String,
        @Path("user_id") userId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
    ): Response<Unit>

    @GET("api/v1/circles/{circle_id}/invitations")
    suspend fun circleInvitations(
        @Path("circle_id") circleId: String,
        @Query("cursor") cursor: String? = null,
        @Query("limit") limit: Int? = null,
    ): Response<InvitationListDto>

    @POST("api/v1/circles/{circle_id}/invitations")
    suspend fun createCircleInvitation(
        @Path("circle_id") circleId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: CreateInvitationRequestDto,
    ): Response<CreatedInvitationDto>

    @GET("api/v1/circles/{circle_id}/invitations/{invitation_id}")
    suspend fun circleInvitation(
        @Path("circle_id") circleId: String,
        @Path("invitation_id") invitationId: String,
    ): Response<InvitationDto>

    @DELETE("api/v1/circles/{circle_id}/invitations/{invitation_id}")
    suspend fun revokeCircleInvitation(
        @Path("circle_id") circleId: String,
        @Path("invitation_id") invitationId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
    ): Response<Unit>

    @POST("api/v1/invitations/preview")
    suspend fun previewInvitation(
        @Body request: InvitationTokenRequestDto,
    ): Response<InvitationPreviewDto>

    @POST("api/v1/invitations/join")
    suspend fun joinCircle(
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: JoinCircleRequestDto,
    ): Response<CircleDto>

    @POST("api/v1/circles/{circle_id}/leave")
    suspend fun leaveCircle(
        @Path("circle_id") circleId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
    ): Response<Unit>

    @Headers("Content-Type: application/merge-patch+json")
    @PATCH("api/v1/circles/{circle_id}/sharing")
    suspend fun updateCircleSharing(
        @Path("circle_id") circleId: String,
        @Body request: UpdateSharingRequestDto,
    ): Response<CircleMemberDto>

    @GET("api/v1/circles/{circle_id}/members/latest")
    suspend fun latestCircleMembers(
        @Path("circle_id") circleId: String,
        @Header("If-None-Match") etag: String? = null,
    ): Response<LatestMembersResponseDto>

    @GET("api/v1/users/{user_id}/timeline")
    suspend fun timeline(
        @Path("user_id") userId: String,
        @Query("date") date: String,
        @Query("timezone") timezone: String,
        @Query("cursor") cursor: String? = null,
        @Query("limit") limit: Int? = null,
        @Header("If-None-Match") etag: String? = null,
    ): Response<TimelineResponseDto>

    @GET("api/v1/users/{user_id}/tracks")
    suspend fun tracks(
        @Path("user_id") userId: String,
        @Query("from") from: String,
        @Query("to") to: String,
        @Query("cursor") cursor: String? = null,
        @Query("limit") limit: Int? = null,
        @Header("If-None-Match") etag: String? = null,
    ): Response<TrackListDto>

    @GET("api/v1/tracks/{track_id}")
    suspend fun track(
        @Path("track_id") trackId: String,
        @Header("If-None-Match") etag: String? = null,
    ): Response<TrackDetailDto>

    @GET("api/v1/tracks/{track_id}/geojson")
    suspend fun trackGeoJson(
        @Path("track_id") trackId: String,
        @Query("max_points") maxPoints: Int? = null,
        @Header("If-None-Match") etag: String? = null,
    ): Response<TrackFeatureCollectionDto>

    @Headers("Content-Type: application/merge-patch+json")
    @PATCH("api/v1/track-segments/{segment_id}/activity")
    suspend fun correctTrackSegmentActivity(
        @Path("segment_id") segmentId: String,
        @Body request: ActivityCorrectionRequestDto,
    ): Response<TrackSegmentDto>

    @DELETE("api/v1/track-segments/{segment_id}/activity")
    suspend fun revertTrackSegmentActivity(
        @Path("segment_id") segmentId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
    ): Response<TrackSegmentDto>

    @GET("api/v1/places")
    suspend fun places(
        @Query("cursor") cursor: String? = null,
        @Query("limit") limit: Int? = null,
        @Query("category") category: String? = null,
        @Header("If-None-Match") etag: String? = null,
    ): Response<PlaceListDto>

    @POST("api/v1/places")
    suspend fun createPlace(
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: CreatePlaceRequestDto,
    ): Response<PlaceDto>

    @GET("api/v1/places/{place_id}")
    suspend fun place(@Path("place_id") placeId: String): Response<PlaceDto>

    @Headers("Content-Type: application/merge-patch+json")
    @PATCH("api/v1/places/{place_id}")
    suspend fun updatePlace(
        @Path("place_id") placeId: String,
        @Body request: UpdatePlaceRequestDto,
    ): Response<PlaceDto>

    @DELETE("api/v1/places/{place_id}")
    suspend fun deletePlace(
        @Path("place_id") placeId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
    ): Response<Unit>

    @GET("api/v1/visits/{visit_id}")
    suspend fun visit(@Path("visit_id") visitId: String): Response<VisitDto>

    @Headers("Content-Type: application/merge-patch+json")
    @PATCH("api/v1/visits/{visit_id}")
    suspend fun reviewVisit(
        @Path("visit_id") visitId: String,
        @Body request: RequestBody,
    ): Response<VisitDto>

    @POST("api/v1/exports")
    suspend fun createExport(
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: CreateExportRequestDto,
    ): Response<ExportJobDto>

    @GET("api/v1/exports/{export_id}")
    suspend fun export(@Path("export_id") exportId: String): Response<ExportJobDto>

    @DELETE("api/v1/exports/{export_id}")
    suspend fun cancelExport(
        @Path("export_id") exportId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
    ): Response<Unit>

    @Streaming
    @GET("api/v1/exports/{export_id}/download")
    suspend fun downloadExport(
        @Path("export_id") exportId: String,
        @Header("Range") range: String? = null,
    ): Response<ResponseBody>

    @POST("api/v1/me/location-data/deletion-preview")
    suspend fun previewLocationDataDeletion(
        @Body request: DeletionScopeDto,
    ): Response<DeletionPreviewDto>

    @HTTP(method = "DELETE", path = "api/v1/me/location-data", hasBody = true)
    suspend fun executeLocationDataDeletion(
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: ExecuteDeletionRequestDto,
    ): Response<DeletionJobDto>

    @GET("api/v1/me/location-data/deletions/{deletion_id}")
    suspend fun locationDataDeletion(
        @Path("deletion_id") deletionId: String,
    ): Response<DeletionJobDto>
}

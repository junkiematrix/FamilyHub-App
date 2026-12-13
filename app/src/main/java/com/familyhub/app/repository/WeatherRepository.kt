package com.familyhub.app.repository

import com.familyhub.app.data.model.WeatherCondition
import com.familyhub.app.data.model.WeatherData
import com.familyhub.app.util.wmoCodeToCondition
import com.familyhub.app.util.wmoCodeToDescription
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

// ── Open-Meteo DTOs ───────────────────────────────────────────────────────────
data class OpenMeteoResponse(
    val current: CurrentWeather?,
    val timezone: String = ""
)

data class CurrentWeather(
    val temperature_2m: Double = 0.0,
    val apparent_temperature: Double = 0.0,
    val relative_humidity_2m: Int = 0,
    val weather_code: Int = 0,
    val wind_speed_10m: Double = 0.0,
    val is_day: Int = 1
)

interface OpenMeteoApi {
    @GET("v1/forecast")
    suspend fun getCurrentWeather(
        @Query("latitude")          lat: Double,
        @Query("longitude")         lng: Double,
        @Query("current")           fields: String = "temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m,is_day",
        @Query("timezone")          timezone: String = "auto",
        @Query("wind_speed_unit")   windUnit: String = "kmh"
    ): OpenMeteoResponse
}

// ── Repository ────────────────────────────────────────────────────────────────
@Singleton
class WeatherRepository @Inject constructor() {

    private val httpClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private val api: OpenMeteoApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://api.open-meteo.com/")
            .client(httpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(OpenMeteoApi::class.java)
    }

    suspend fun getWeather(lat: Double, lng: Double): WeatherData = withContext(Dispatchers.IO) {
        if (lat == 0.0 && lng == 0.0) {
            return@withContext WeatherData(
                temperature = 26.0,
                feelsLike = 28.0,
                humidity = 55,
                condition = WeatherCondition.CLEAR,
                conditionDescription = "Clear Sky",
                windSpeed = 12.0,
                localTime = java.time.LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")),
                timezone = "Auto"
            )
        }
        try {
            val response = api.getCurrentWeather(lat, lng)
            val current = response.current ?: return@withContext WeatherData()

            val condition = wmoCodeToCondition(current.weather_code)
            val description = wmoCodeToDescription(current.weather_code)

            // Get local time at receiver's timezone
            val localTimeStr = try {
                val zone = ZoneId.of(response.timezone.ifBlank { "UTC" })
                LocalTime.now(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
            } catch (e: Exception) {
                "--:--"
            }

            WeatherData(
                temperature          = current.temperature_2m,
                feelsLike            = current.apparent_temperature,
                humidity             = current.relative_humidity_2m,
                condition            = condition,
                conditionDescription = description,
                windSpeed            = current.wind_speed_10m,
                localTime            = localTimeStr,
                timezone             = response.timezone
            )
        } catch (e: Exception) {
            WeatherData(conditionDescription = "Unable to fetch weather")
        }
    }
}

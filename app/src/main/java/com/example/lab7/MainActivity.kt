package com.example.lab7

import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.google.android.material.button.MaterialButton
import com.google.android.material.textview.MaterialTextView
import com.google.firebase.database.*
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject
import java.io.IOException

@Entity(tableName = "sensor_data")
data class SensorData(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    val temperature: Double,
    val humidity: Double,
    val light: Double,
    val timestamp: Long,
    val synced: Boolean = false
)

@Dao
interface SensorDao {
    @Query("SELECT * FROM sensor_data ORDER BY timestamp DESC LIMIT 50")
    suspend fun getLatest(): List<SensorData>

    @Query("SELECT * FROM sensor_data WHERE synced = 0")
    suspend fun getUnsynced(): List<SensorData>

    @Insert
    suspend fun insert(data: SensorData)

    @Query("UPDATE sensor_data SET synced = 1 WHERE id IN (:ids)")
    suspend fun markSynced(ids: List<Int>)

    @Query("SELECT AVG(temperature) FROM sensor_data")
    suspend fun getAvgTemperature(): Double?

    @Query("SELECT AVG(humidity) FROM sensor_data")
    suspend fun getAvgHumidity(): Double?

    @Query("SELECT COUNT(*) FROM sensor_data")
    suspend fun getCount(): Int
}

@Database(entities = [SensorData::class], version = 1)
abstract class AppDatabase : RoomDatabase() {
    abstract fun sensorDao(): SensorDao
}

class MainActivity : AppCompatActivity() {

    private lateinit var db: AppDatabase
    private lateinit var firebase: DatabaseReference
    private val client = OkHttpClient()
    private var dataJob: Job? = null

    private lateinit var chart: LineChart
    private lateinit var tvTemp: MaterialTextView
    private lateinit var tvHumidity: MaterialTextView
    private lateinit var tvLight: MaterialTextView
    private lateinit var tvStats: MaterialTextView
    private lateinit var tvStatus: MaterialTextView
    private lateinit var tvCooling: MaterialTextView
    private lateinit var tvHumidifier: MaterialTextView
    private lateinit var tvBlinds: MaterialTextView
    private lateinit var btnSync: MaterialButton

    private val API_URL = "http://10.0.2.2:8000"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        db = Room.databaseBuilder(applicationContext, AppDatabase::class.java, "wine-db").build()
        firebase = FirebaseDatabase.getInstance().reference.child("wine_cellar")

        initUI()
        startDataCollection()
        setupFirebaseListeners()
    }

    private fun initUI() {
        chart = findViewById(R.id.chart)
        tvTemp = findViewById(R.id.tvTemp)
        tvHumidity = findViewById(R.id.tvHumidity)
        tvLight = findViewById(R.id.tvLight)
        tvStats = findViewById(R.id.tvStats)
        tvStatus = findViewById(R.id.tvStatus)
        tvCooling = findViewById(R.id.tvCooling)
        tvHumidifier = findViewById(R.id.tvHumidifier)
        tvBlinds = findViewById(R.id.tvBlinds)
        btnSync = findViewById(R.id.btnSync)

        chart.apply {
            description.isEnabled = false
            setTouchEnabled(true)
            setPinchZoom(true)
        }

        btnSync.setOnClickListener { syncWithFirebase() }
    }

    private fun startDataCollection() {
        dataJob = lifecycleScope.launch {
            while (isActive) {
                try {
                    getSensorData()
                    delay(2000)
                } catch (e: Exception) {
                    Log.e("HTTP_ERROR", "Request failed", e)
                    withContext(Dispatchers.Main) { tvStatus.text = "Offline" }
                }
            }
        }
    }

    private fun getSensorData() {
        val request = Request.Builder().url("$API_URL/state").build()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.e("HTTP_ERROR", "Request failed", e)
                runOnUiThread { tvStatus.text = "Offline" }
            }

            override fun onResponse(call: Call, response: Response) {
                response.body?.string()?.let { json ->
                    val obj = JSONObject(json)
                    val sensors = obj.getJSONObject("sensors")
                    val devices = obj.getJSONObject("devices")

                    val temp = sensors.getDouble("temperature")
                    val humidity = sensors.getDouble("humidity")
                    val light = sensors.getDouble("light")
                    val timestamp = sensors.getLong("timestamp")

                    runOnUiThread {
                        updateDevicesUI(
                            devices.getJSONObject("cooling_system"),
                            devices.getJSONObject("humidifier"),
                            devices.getJSONObject("blinds")
                        )
                        tvStatus.text = "Online"
                    }

                    lifecycleScope.launch(Dispatchers.IO) {
                        db.sensorDao().insert(
                            SensorData(
                                temperature = temp,
                                humidity = humidity,
                                light = light,
                                timestamp = timestamp
                            )
                        )
                        updateUI(temp, humidity, light)
                    }
                }
            }
        })
    }

    private fun updateDevicesUI(cooling: JSONObject, humidifier: JSONObject, blinds: JSONObject) {
        tvCooling.text = if (cooling.getBoolean("enabled"))
            "Система охолодження: Включено, потужність ${cooling.getInt("power")}"
        else "Система охолодження: Вимкнено"

        tvHumidifier.text = if (humidifier.getBoolean("enabled"))
            "Зволожувач: Включено"
        else "Зволожувач: Вимкнено"

        tvBlinds.text = when (blinds.getInt("position")) {
            1 -> "Жалюзі: Відкрито"
            2 -> "Жалюзі: Напівзакрито"
            3 -> "Жалюзі: Закрито"
            else -> "Жалюзі: Невідомо"
        }
    }

    private suspend fun updateUI(temp: Double, humidity: Double, light: Double) = withContext(Dispatchers.Main) {
        tvTemp.text = "Температура: ${temp} °C"
        tvHumidity.text = "Вологість: ${humidity} %"
        tvLight.text = "Освітлення: ${light} lux"

        val count = withContext(Dispatchers.IO) { db.sensorDao().getCount() }
        val avgTemp = withContext(Dispatchers.IO) { db.sensorDao().getAvgTemperature() ?: 0.0 }
        val avgHumidity = withContext(Dispatchers.IO) { db.sensorDao().getAvgHumidity() ?: 0.0 }

        tvStats.text = "Записів: $count | Середня температура: ${"%.1f".format(avgTemp)} °C | Середня вологість: ${"%.1f".format(avgHumidity)} %"

        updateChart()
    }

    private suspend fun updateChart() = withContext(Dispatchers.IO) {
        val data = db.sensorDao().getLatest().reversed()
        val entries = data.mapIndexed { i, s -> Entry(i.toFloat(), s.temperature.toFloat()) }

        withContext(Dispatchers.Main) {
            val dataSet = LineDataSet(entries, "Температура °C").apply {
                setDrawCircles(false)
                setDrawValues(false)
                lineWidth = 2f
                mode = LineDataSet.Mode.CUBIC_BEZIER
                color = android.graphics.Color.RED
            }

            chart.data = LineData(dataSet)
            chart.axisRight.isEnabled = false
            chart.description.isEnabled = false
            chart.invalidate()
        }
    }

    private fun syncWithFirebase() {
        lifecycleScope.launch(Dispatchers.IO) {
            val unsynced = db.sensorDao().getUnsynced()
            unsynced.forEach {
                firebase.child("sensors").push().setValue(
                    mapOf(
                        "temperature" to it.temperature,
                        "humidity" to it.humidity,
                        "light" to it.light,
                        "timestamp" to it.timestamp
                    )
                )
            }
            db.sensorDao().markSynced(unsynced.map { it.id })

            withContext(Dispatchers.Main) {
                tvStatus.text = "Синхронізовано"
                Toast.makeText(this@MainActivity, "Дані синхронізовані", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupFirebaseListeners() {
        firebase.child("sensors").limitToLast(1)
            .addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {}
                override fun onCancelled(error: DatabaseError) {}
            })
    }

    override fun onDestroy() {
        super.onDestroy()
        dataJob?.cancel()
    }
}

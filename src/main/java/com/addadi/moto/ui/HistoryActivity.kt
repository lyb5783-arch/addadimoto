package com.addadi.moto.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.addadi.moto.R
import com.addadi.moto.data.StorageRepository
import com.addadi.moto.data.Trip
import com.addadi.moto.databinding.ActivityHistoryBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHistoryBinding
    private lateinit var adapter: TripAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }

        adapter = TripAdapter { trip -> confirmDeleteTrip(trip) }
        binding.rvTrips.layoutManager = LinearLayoutManager(this)
        binding.rvTrips.adapter = adapter

        loadTrips()
    }

    private fun loadTrips() {
        val trips = StorageRepository.getTrips(this)
        adapter.submitList(trips)

        val totalKm = trips.sumOf { it.distanceMeters } / 1000.0
        binding.tvHistorySummary.text = String.format(Locale.US, "%d رحلة • %.1f كم", trips.size, totalKm)

        if (trips.isEmpty()) {
            binding.tvEmptyHistory.visibility = View.VISIBLE
            binding.rvTrips.visibility = View.GONE
        } else {
            binding.tvEmptyHistory.visibility = View.GONE
            binding.rvTrips.visibility = View.VISIBLE
        }
    }

    private fun confirmDeleteTrip(trip: Trip) {
        val kmText = String.format(Locale.US, "%.2f كم", trip.distanceMeters / 1000.0)
        MaterialAlertDialogBuilder(this)
            .setTitle("حذف الرحلة ($kmText)")
            .setMessage("هل تريد خصم هذه المسافة من العداد الكلي وعداد الدهن أيضاً؟ (مفيد إذا كانت الرحلة بالسيارة وليست بالدراجة)")
            .setPositiveButton("احذف واخصم المسافة") { _, _ ->
                StorageRepository.deleteTrip(this, trip.id, subtractFromOdometer = true)
                loadTrips()
            }
            .setNeutralButton("حذف من السجل فقط") { _, _ ->
                StorageRepository.deleteTrip(this, trip.id, subtractFromOdometer = false)
                loadTrips()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private class TripAdapter(
        private val onDelete: (Trip) -> Unit
    ) : RecyclerView.Adapter<TripAdapter.TripViewHolder>() {

        private var items: List<Trip> = emptyList()
        private val dateFormat = SimpleDateFormat("yyyy/MM/dd - hh:mm a", Locale.US)

        fun submitList(list: List<Trip>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TripViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_trip, parent, false)
            return TripViewHolder(view)
        }

        override fun onBindViewHolder(holder: TripViewHolder, position: Int) {
            val trip = items[position]
            val durationMin = ((trip.endTimeMs - trip.startTimeMs) / 60_000L).coerceAtLeast(1L)

            holder.tvDate.text = dateFormat.format(Date(trip.startTimeMs))
            holder.tvMode.text = if (trip.isAuto) "تلقائي" else "يدوي"
            holder.tvDist.text = String.format(Locale.US, "%.2f كم", trip.distanceMeters / 1000.0)
            holder.tvBike.text = "• ${trip.bikeName}"
            holder.tvDuration.text = "المدة: $durationMin د"
            holder.tvMax.text = "أعلى: ${trip.maxSpeedKmh.toInt()} كم/س"
            holder.tvAvg.text = "معدل: ${trip.avgSpeedKmh.toInt()} كم/س"
            holder.btnDelete.setOnClickListener { onDelete(trip) }
        }

        override fun getItemCount(): Int = items.size

        class TripViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvDate: TextView = view.findViewById(R.id.tvTripDate)
            val tvMode: TextView = view.findViewById(R.id.tvTripMode)
            val tvDist: TextView = view.findViewById(R.id.tvTripDist)
            val tvBike: TextView = view.findViewById(R.id.tvTripBike)
            val tvDuration: TextView = view.findViewById(R.id.tvTripDuration)
            val tvMax: TextView = view.findViewById(R.id.tvTripMax)
            val tvAvg: TextView = view.findViewById(R.id.tvTripAvg)
            val btnDelete: ImageButton = view.findViewById(R.id.btnDeleteTrip)
        }
    }
}

package com.partybox.photobooth

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class EventActivity : BaseActivity() {

    companion object {
        private const val FRAME_PICK_REQUEST = 1001
    }

    private lateinit var etEventName: EditText
    private lateinit var btnCreateEvent: Button
    private lateinit var btnStartCamera: Button
    private lateinit var btnBack: Button
    private lateinit var tvCurrentEvent: TextView
    private lateinit var recyclerView: RecyclerView
    private lateinit var sharedPreferences: SharedPreferences

    private val eventList = mutableListOf<String>()

    /** Holds the event name entered by the user while FrameSelectionActivity is open. */
    private var pendingEventName: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_event)

        sharedPreferences = getSharedPreferences("PartyBoxPrefs", MODE_PRIVATE)

        initViews()
        loadEvents()
        setupClickListeners()
    }

    private fun initViews() {
        etEventName = findViewById(R.id.etEventName)
        btnCreateEvent = findViewById(R.id.btnCreateEvent)
        btnStartCamera = findViewById(R.id.btnStartCamera)
        btnBack = findViewById(R.id.btnBack)
        tvCurrentEvent = findViewById(R.id.tvCurrentEvent)
        recyclerView = findViewById(R.id.recyclerViewEvents)
        recyclerView.layoutManager = LinearLayoutManager(this)

        val currentEvent = sharedPreferences.getString("CURRENT_EVENT", "No Event Selected")
        tvCurrentEvent.text = "Current Event: $currentEvent"
    }

    private fun loadEvents() {
        eventList.clear()
        val savedEvents = sharedPreferences.getStringSet("EVENTS", emptySet()) ?: emptySet()
        eventList.addAll(savedEvents.sorted())
        recyclerView.adapter = EventAdapter(eventList) { event, action ->
            when (action) {
                "SELECT" -> selectEvent(event)
                "DELETE" -> deleteEvent(event)
            }
        }
    }

    private fun setupClickListeners() {
        btnBack.setOnClickListener { finish() }

        btnCreateEvent.setOnClickListener {
            val eventName = etEventName.text.toString().trim()
            if (eventName.isEmpty()) {
                Toast.makeText(this, "Please enter event name!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val savedEvents = sharedPreferences.getStringSet("EVENTS", emptySet()) ?: emptySet()
            if (savedEvents.contains(eventName)) {
                Toast.makeText(this, "Event already exists!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // Launch frame selection before committing the event.
            pendingEventName = eventName
            val intent = Intent(this, FrameSelectionActivity::class.java)
            intent.putExtra(FrameSelectionActivity.EXTRA_SETUP_MODE, true)
            @Suppress("DEPRECATION")
            startActivityForResult(intent, FRAME_PICK_REQUEST)
        }

        btnStartCamera.setOnClickListener {
            val currentEvent = sharedPreferences.getString("CURRENT_EVENT", "")
            if (currentEvent.isNullOrEmpty()) {
                Toast.makeText(this, "Please select an event first!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startActivity(Intent(this, CameraActivity::class.java))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FRAME_PICK_REQUEST) {
            val name = pendingEventName
            pendingEventName = null
            if (resultCode == RESULT_OK && name != null) {
                val frameId = data?.getStringExtra(FrameSelectionActivity.EXTRA_RESULT_FRAME_ID) ?: ""
                saveEventWithFrame(name, frameId)
            }
            // RESULT_CANCELED means the user backed out — event is not created.
        }
    }

    private fun saveEventWithFrame(eventName: String, frameId: String) {
        val savedEvents = sharedPreferences.getStringSet("EVENTS", emptySet())?.toMutableSet()
            ?: mutableSetOf()
        savedEvents.add(eventName)
        sharedPreferences.edit()
            .putStringSet("EVENTS", savedEvents)
            .putString("CURRENT_EVENT", eventName)
            .putString("FRAME_$eventName", frameId)
            .apply()
        Toast.makeText(this, "Event '$eventName' saved!", Toast.LENGTH_SHORT).show()
        etEventName.text.clear()
        loadEvents()
        tvCurrentEvent.text = "Current Event: $eventName"
    }

    private fun selectEvent(eventName: String) {
        sharedPreferences.edit()
            .putString("CURRENT_EVENT", eventName)
            .apply()
        tvCurrentEvent.text = "Current Event: $eventName"
        Toast.makeText(this, "Event '$eventName' selected!", Toast.LENGTH_SHORT).show()
    }

    private fun deleteEvent(eventName: String) {
        val savedEvents = sharedPreferences.getStringSet("EVENTS", emptySet())?.toMutableSet()
            ?: mutableSetOf()
        savedEvents.remove(eventName)

        val currentEvent = sharedPreferences.getString("CURRENT_EVENT", "")
        val editor = sharedPreferences.edit()
        editor.putStringSet("EVENTS", savedEvents)
        editor.remove("FRAME_$eventName")
        if (currentEvent == eventName) {
            editor.putString("CURRENT_EVENT", "")
            tvCurrentEvent.text = "Current Event: No Event Selected"
        }
        editor.apply()
        Toast.makeText(this, "Event '$eventName' deleted!", Toast.LENGTH_SHORT).show()
        loadEvents()
    }

    inner class EventAdapter(
        private val events: List<String>,
        private val onAction: (String, String) -> Unit
    ) : RecyclerView.Adapter<EventAdapter.EventViewHolder>() {

        inner class EventViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvEventName: TextView = view.findViewById(R.id.tvEventName)
            val btnSelect: Button = view.findViewById(R.id.btnSelectEvent)
            val btnDelete: Button = view.findViewById(R.id.btnDeleteEvent)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EventViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_event, parent, false)
            return EventViewHolder(view)
        }

        override fun onBindViewHolder(holder: EventViewHolder, position: Int) {
            val event = events[position]
            holder.tvEventName.text = event

            val currentEvent = sharedPreferences.getString("CURRENT_EVENT", "")
            if (event == currentEvent) {
                holder.itemView.setBackgroundColor(android.graphics.Color.parseColor("#2A0015"))
            } else {
                holder.itemView.setBackgroundColor(android.graphics.Color.parseColor("#111111"))
            }

            holder.btnSelect.setOnClickListener { onAction(event, "SELECT") }
            holder.btnDelete.setOnClickListener { onAction(event, "DELETE") }
        }

        override fun getItemCount() = events.size
    }
}

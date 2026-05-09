package com.partybox.photobooth

import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.firebase.storage.FirebaseStorage

class GalleryActivity : BaseActivity() {

    private lateinit var recyclerView: RecyclerView
    private lateinit var btnDeleteAll: Button
    private lateinit var btnQrDownload: Button
    private lateinit var btnBack: Button
    private val photoList = mutableListOf<Uri>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_gallery)

        initViews()
        loadPhotos()
        setupClickListeners()
    }

    private fun initViews() {
        recyclerView = findViewById(R.id.recyclerView)
        btnDeleteAll = findViewById(R.id.btnDeleteAll)
        btnQrDownload = findViewById(R.id.btnQrDownload)
        btnBack = findViewById(R.id.btnBack)
        recyclerView.layoutManager = GridLayoutManager(this, 3)
    }

    private fun setupClickListeners() {
        btnBack.setOnClickListener { finish() }

        btnDeleteAll.setOnClickListener {
            val intent = Intent(this, AdminPinActivity::class.java)
            intent.putExtra("DESTINATION", "DELETE")
            startActivityForResult(intent, 100)
        }

        btnQrDownload.setOnClickListener {
            generateBulkQRCode()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100 && resultCode == RESULT_OK) {
            deleteAllPhotos()
        }
    }

    private fun generateBulkQRCode() {
        if (photoList.isEmpty()) {
            Toast.makeText(this, "No photos to share!", Toast.LENGTH_SHORT).show()
            return
        }

        val sharedPreferences = getSharedPreferences("PartyBoxPrefs", MODE_PRIVATE)
        val eventName = sharedPreferences.getString("CURRENT_EVENT", "PartyBox") ?: "PartyBox"
        val photoCount = photoList.size

        // Build a real Firebase Storage folder URL for this event.
        // Format: https://firebasestorage.googleapis.com/v0/b/{bucket}/o?prefix=events/{event}/
        // Because Storage rules are public (allow read: if true), scanning this QR
        // returns a JSON list of all uploaded files in the event folder — no hardcoded
        // third-party domains.
        val bucket = FirebaseStorage.getInstance().reference.bucket
        val encodedPrefix = Uri.encode("events/$eventName/")
        val galleryUrl = "https://firebasestorage.googleapis.com/v0/b/$bucket/o?prefix=$encodedPrefix"

        val intent = Intent(this, QRCodeActivity::class.java)
        intent.putExtra("PHOTO_URI", galleryUrl)
        intent.putExtra("IS_BULK", true)
        intent.putExtra("PHOTO_COUNT", photoCount)
        startActivity(intent)
    }

    private fun loadPhotos() {
        photoList.clear()

        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("%PartyBox%")
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            sortOrder
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val uri = ContentUris.withAppendedId(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id
                )
                photoList.add(uri)
            }
        }

        recyclerView.adapter = PhotoAdapter(photoList)

        if (photoList.isEmpty()) {
            Toast.makeText(this, "No photos found!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun deleteAllPhotos() {
        photoList.forEach { uri ->
            contentResolver.delete(uri, null, null)
        }
        photoList.clear()
        recyclerView.adapter?.notifyDataSetChanged()
        Toast.makeText(this, "All photos deleted successfully!", Toast.LENGTH_SHORT).show()
    }

    inner class PhotoAdapter(private val photos: List<Uri>) :
        RecyclerView.Adapter<PhotoAdapter.PhotoViewHolder>() {

        inner class PhotoViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val imageView: ImageView = view.findViewById(R.id.ivGridPhoto)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PhotoViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_photo, parent, false)
            return PhotoViewHolder(view)
        }

        override fun onBindViewHolder(holder: PhotoViewHolder, position: Int) {
            Glide.with(this@GalleryActivity)
                .load(photos[position])
                .centerCrop()
                .into(holder.imageView)

            holder.itemView.setOnClickListener {
                val intent = Intent(this@GalleryActivity, PhotoFullScreenActivity::class.java)
                intent.putExtra("PHOTO_URI", photos[position].toString())
                startActivity(intent)
            }
        }

        override fun getItemCount() = photos.size
    }
}

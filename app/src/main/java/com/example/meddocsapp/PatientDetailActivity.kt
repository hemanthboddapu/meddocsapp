package com.example.meddocsapp

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.floatingactionbutton.FloatingActionButton
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PatientDetailActivity : AppCompatActivity() {

    private lateinit var toolbar: MaterialToolbar
    private lateinit var patientNameTextView: TextView
    private lateinit var patientDetailsTextView: TextView
    private lateinit var filesRecyclerView: RecyclerView
    private lateinit var addFileFab: FloatingActionButton
    private lateinit var emptyFilesLayout: View
    private lateinit var fileAdapter: FileAdapter
    private var patient: Patient? = null
    private var currentPhotoUri: Uri? = null
    private var currentPhotoFile: File? = null

    private val patientViewModel: PatientViewModel by viewModels {
        PatientViewModelFactory((application as MedDocsApplication).repository)
    }

    private val addFileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.clipData?.let { clipData ->
                for (i in 0 until clipData.itemCount) {
                    copyFileToInternalStorage(clipData.getItemAt(i).uri)
                }
            } ?: result.data?.data?.also { uri ->
                copyFileToInternalStorage(uri)
            }
        }
    }

    private val takePictureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            // The image is already saved to the file by the camera
            // We just need to register it in the database
            currentPhotoFile?.let { file ->
                if (file.exists() && file.length() > 0) {
                    val patientFile = PatientFile(
                        patientId = patient!!.id,
                        uri = Uri.fromFile(file).toString(),
                        mimeType = "image/jpeg",
                        fileName = file.name,
                        size = file.length(),
                        createdAt = System.currentTimeMillis()
                    )
                    patientViewModel.insertFile(patientFile)
                    Toast.makeText(this, "Photo saved", Toast.LENGTH_SHORT).show()
                    AppLogger.d("PatientDetail", "Photo saved: ${file.absolutePath}, size: ${file.length()}")
                } else {
                    Toast.makeText(this, "Failed to save photo", Toast.LENGTH_SHORT).show()
                    AppLogger.e("PatientDetail", "Photo file empty or doesn't exist: ${file.absolutePath}")
                }
            }
        }
        currentPhotoFile = null
        currentPhotoUri = null
    }

    private val audioRecorderLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra("AUDIO_FILE_PATH")?.let { path ->
                val file = File(path)
                if (file.exists()) {
                    val patientFile = PatientFile(
                        patientId = patient!!.id,
                        uri = Uri.fromFile(file).toString(),
                        mimeType = "audio/mp4",
                        fileName = file.name,
                        size = file.length(),
                        createdAt = System.currentTimeMillis()
                    )
                    patientViewModel.insertFile(patientFile)
                    Toast.makeText(this, "Audio saved", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val textNoteLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra("NOTE_FILE_PATH")?.let { path ->
                val file = File(path)
                if (file.exists()) {
                    val patientFile = PatientFile(
                        patientId = patient!!.id,
                        uri = Uri.fromFile(file).toString(),
                        mimeType = "text/plain",
                        fileName = file.name,
                        size = file.length(),
                        createdAt = System.currentTimeMillis()
                    )
                    patientViewModel.insertFile(patientFile)
                    Toast.makeText(this, "Note saved", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_patient_detail)

        toolbar = findViewById(R.id.toolbar)
        patientNameTextView = findViewById(R.id.patient_name_text_view)
        patientDetailsTextView = findViewById(R.id.patient_details_text_view)
        filesRecyclerView = findViewById(R.id.files_recycler_view)
        addFileFab = findViewById(R.id.add_file_fab)
        emptyFilesLayout = findViewById(R.id.empty_files_layout)

        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Patient"

        patient = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_PATIENT, Patient::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_PATIENT)
        }

        if (patient == null) {
            finish()
            return
        }

        renderHeader(patient!!)

        fileAdapter = FileAdapter(
            onFileClicked = { patientFile ->
                openFile(patientFile)
            },
            onDeleteClicked = { patientFile ->
                // Move to recycle bin instead of permanent delete
                AlertDialog.Builder(this)
                    .setTitle("Delete File")
                    .setMessage("Move this file to recycle bin?")
                    .setPositiveButton("Delete") { _, _ ->
                        patientViewModel.moveFileToRecycleBin(patientFile)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            },
            onRenameClicked = { patientFile ->
                showRenameDialog(patientFile)
            },
            onShareClicked = { patientFile ->
                shareFile(patientFile)
            }
        )
        filesRecyclerView.adapter = fileAdapter
        filesRecyclerView.layoutManager = LinearLayoutManager(this)

        patientViewModel.getFilesForPatient(patient!!.id).observe(this) { files ->
            files?.let {
                fileAdapter.submitList(it)
                updateFilesEmptyState(it.isEmpty())
            }
        }

        addFileFab.setOnClickListener {
            showAddContentDialog()
        }
    }

    private fun renderHeader(p: Patient) {
        patientNameTextView.text = PatientFormat.titleCase(p.name)
        patientDetailsTextView.text = buildString {
            append("Bed ${p.bedNumber}")
            if (p.patientIdNumber.isNotBlank()) append(" · ${p.patientIdNumber}")
        }
        findViewById<TextView>(R.id.patient_status_badge).apply {
            text = p.status
            setBackgroundResource(if (p.status == "Active") R.drawable.status_badge_active else R.drawable.status_badge_discharged)
        }
        Glide.with(this).load(AvatarHelper.getAvatarResource(p.gender, p.dob)).circleCrop()
            .into(findViewById(R.id.patient_avatar))

        val rows = findViewById<android.widget.LinearLayout>(R.id.patient_info_rows)
        rows.removeAllViews()
        val date = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
        PatientFormat.infoRows(p, date).forEach { (label, value) ->
            val row = layoutInflater.inflate(R.layout.item_info_row, rows, false)
            row.findViewById<TextView>(R.id.info_label).text = label
            row.findViewById<TextView>(R.id.info_value).text = value
            rows.addView(row)
        }
        rows.visibility = if (rows.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun showAddContentDialog() {
        val options = arrayOf(
            "Choose files",
            "Take photo",
            "Record voice note",
            "Write text note"
        )
        AlertDialog.Builder(this)
            .setTitle("Add document")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> browseFiles()
                    1 -> takePhoto()
                    2 -> recordAudio()
                    3 -> addTextNote()
                }
            }
            .show()
    }

    private fun browseFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        addFileLauncher.launch(intent)
    }

    private fun takePhoto() {
        // Check if camera is available
        val cameraIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        if (cameraIntent.resolveActivity(packageManager) == null) {
            Toast.makeText(this, "No camera app available", Toast.LENGTH_SHORT).show()
            return
        }

        // Check camera permission
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST)
            return
        }

        launchCamera()
    }

    private fun launchCamera() {
        try {
            val photoFile = createImageFile()
            photoFile?.let {
                currentPhotoFile = it  // Store the file reference
                currentPhotoUri = FileProvider.getUriForFile(
                    this,
                    "${packageName}.provider",
                    it
                )
                val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    putExtra(MediaStore.EXTRA_OUTPUT, currentPhotoUri)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                takePictureLauncher.launch(intent)
            } ?: run {
                Toast.makeText(this, "Failed to create image file", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            AppLogger.e("PatientDetail", "Error launching camera", e)
            Toast.makeText(this, "Error launching camera: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                launchCamera()
            } else {
                Toast.makeText(this, "Camera permission required to take photos", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun createImageFile(): File? {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "IMG_${timeStamp}.jpg"
        return try {
            File(filesDir, fileName)
        } catch (e: IOException) {
            AppLogger.e("PatientDetail", "Error creating image file", e)
            null
        }
    }

    private fun recordAudio() {
        val intent = Intent(this, AudioRecorderActivity::class.java).apply {
            putExtra("PATIENT_ID", patient?.id)
            putExtra("PATIENT_NAME", patient?.name)
        }
        audioRecorderLauncher.launch(intent)
    }

    private fun addTextNote() {
        val intent = Intent(this, TextNoteActivity::class.java).apply {
            putExtra("PATIENT_ID", patient?.id)
            putExtra("PATIENT_NAME", patient?.name)
        }
        textNoteLauncher.launch(intent)
    }

    private fun updateFilesEmptyState(isEmpty: Boolean) {
        if (isEmpty) {
            filesRecyclerView.visibility = View.GONE
            emptyFilesLayout.visibility = View.VISIBLE
        } else {
            filesRecyclerView.visibility = View.VISIBLE
            emptyFilesLayout.visibility = View.GONE
        }
    }

    private fun copyFileToInternalStorage(uri: Uri) {
        val mimeType = contentResolver.getType(uri)
        if (patient != null && mimeType != null) {
            val cursor = contentResolver.query(uri, null, null, null, null)
            val nameIndex = cursor?.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor?.getColumnIndex(OpenableColumns.SIZE)
            cursor?.moveToFirst()
            val fileName = nameIndex?.let { cursor.getString(it) } ?: "shared_file"
            val size = sizeIndex?.let { cursor.getLong(it) } ?: 0
            cursor?.close()

            val file = File(filesDir, fileName)
            try {
                contentResolver.openInputStream(uri)?.use { inputStream ->
                    FileOutputStream(file).use { outputStream ->
                        inputStream.copyTo(outputStream)
                    }
                }
                val patientFile = PatientFile(
                    patientId = patient!!.id,
                    uri = Uri.fromFile(file).toString(),
                    mimeType = mimeType,
                    fileName = fileName,
                    size = size,
                    createdAt = System.currentTimeMillis()
                )
                patientViewModel.insertFile(patientFile)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun showRenameDialog(patientFile: PatientFile) {
        val editText = android.widget.EditText(this).apply {
            setText(patientFile.fileName)
            selectAll()
            setPadding(48, 32, 48, 16)
        }

        AlertDialog.Builder(this)
            .setTitle("Rename File")
            .setView(editText)
            .setPositiveButton("Rename") { _, _ ->
                val newName = editText.text.toString().trim()
                if (newName.isNotEmpty()) {
                    val updatedFile = patientFile.copy(fileName = newName)
                    patientViewModel.updateFile(updatedFile)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Open a file with the appropriate external app
     */
    private fun openFile(patientFile: PatientFile) {
        if (patientFile.mimeType.startsWith("image/")) {
            // Open images in built-in viewer
            val intent = Intent(this, ImageViewActivity::class.java)
            intent.putExtra(ImageViewActivity.EXTRA_IMAGE_URI, patientFile.uri)
            startActivity(intent)
        } else {
            // For non-image files, use FileProvider
            try {
                val file = File(Uri.parse(patientFile.uri).path!!)
                if (!file.exists()) {
                    Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show()
                    return
                }

                val contentUri = FileProvider.getUriForFile(
                    this,
                    "${packageName}.provider",
                    file
                )

                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, patientFile.mimeType)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

                // Check if any app can handle this intent
                val activities = packageManager.queryIntentActivities(intent, 0)
                if (activities.isNotEmpty()) {
                    startActivity(intent)
                } else {
                    // Try with a generic mime type
                    val genericIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(contentUri, "*/*")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val genericActivities = packageManager.queryIntentActivities(genericIntent, 0)
                    if (genericActivities.isNotEmpty()) {
                        startActivity(Intent.createChooser(genericIntent, "Open with"))
                    } else {
                        Toast.makeText(this, "No app found to open ${patientFile.mimeType} files", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                AppLogger.e("PatientDetailActivity", "Error opening file: ${e.message}", e)
                Toast.makeText(this, "Error opening file: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Share a single file with patient info
     */
    private fun shareFile(patientFile: PatientFile) {
        try {
            val file = File(Uri.parse(patientFile.uri).path!!)
            if (!file.exists()) {
                Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show()
                return
            }

            val contentUri = FileProvider.getUriForFile(this, "${packageName}.provider", file)

            val patientInfo = buildPatientInfoText()

            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = patientFile.mimeType
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_TEXT, patientInfo)
                putExtra(Intent.EXTRA_SUBJECT, "Patient File: ${patient?.name}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Share file"))
        } catch (e: Exception) {
            AppLogger.e("PatientDetailActivity", "Error sharing file: ${e.message}", e)
            Toast.makeText(this, "Error sharing file", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Share multiple files with patient info
     */
    private fun shareMultipleFiles(files: List<PatientFile>) {
        try {
            val uris = ArrayList<Uri>()
            for (patientFile in files) {
                val file = File(Uri.parse(patientFile.uri).path!!)
                if (file.exists()) {
                    val contentUri = FileProvider.getUriForFile(this, "${packageName}.provider", file)
                    uris.add(contentUri)
                }
            }

            if (uris.isEmpty()) {
                Toast.makeText(this, "No files to share", Toast.LENGTH_SHORT).show()
                return
            }

            val patientInfo = buildPatientInfoText()

            val shareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                putExtra(Intent.EXTRA_TEXT, patientInfo)
                putExtra(Intent.EXTRA_SUBJECT, "Patient Files: ${patient?.name}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Share files"))
        } catch (e: Exception) {
            AppLogger.e("PatientDetailActivity", "Error sharing files: ${e.message}", e)
            Toast.makeText(this, "Error sharing files", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildPatientInfoText(): String {
        val sb = StringBuilder()
        sb.append("Patient: ${patient?.name}\n")
        if (!patient?.patientIdNumber.isNullOrEmpty()) {
            sb.append("Patient ID: ${patient?.patientIdNumber}\n")
        }
        sb.append("Bed Number: ${patient?.bedNumber}\n")
        sb.append("Status: ${patient?.status}")
        return sb.toString()
    }

    private fun openCompareActivity() {
        patient?.let {
            val intent = Intent(this, ImageCompareActivity::class.java)
            intent.putExtra(ImageCompareActivity.EXTRA_PATIENT, it)
            startActivity(intent)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.patient_detail_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_take_picture -> {
                takePhoto()
                true
            }
            R.id.action_compare -> {
                openCompareActivity()
                true
            }
            R.id.action_export -> {
                exportPatientData()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }


    private fun exportPatientData() {
        patient?.let { patient ->
            patientViewModel.getFilesForPatient(patient.id).observe(this) { files ->
                if (files.isNullOrEmpty()) {
                    Toast.makeText(this, "No files to export", Toast.LENGTH_SHORT).show()
                    return@observe
                }

                val zipFile = File(getExternalFilesDir(null), "${patient.name}_${patient.id}.zip")
                try {
                    ZipOutputStream(FileOutputStream(zipFile)).use { zipOutputStream ->
                        // Add patient details to a text file
                        zipOutputStream.putNextEntry(ZipEntry("patient_details.txt"))
                        zipOutputStream.write("Name: ${patient.name}\n".toByteArray())
                        zipOutputStream.write("Bed Number: ${patient.bedNumber}\n".toByteArray())
                        zipOutputStream.write("Status: ${patient.status}\n".toByteArray())
                        patient.gender?.let { zipOutputStream.write("Gender: $it\n".toByteArray()) }
                        patient.dob?.let { zipOutputStream.write("DOB: $it\n".toByteArray()) }
                        patient.problem?.let { zipOutputStream.write("Problem: $it\n".toByteArray()) }
                        zipOutputStream.closeEntry()

                        // Add files
                        files.forEach { patientFile ->
                            val uri = Uri.parse(patientFile.uri)
                            val fileName = uri.lastPathSegment?.substringAfterLast('/') ?: "unknown_file"
                            contentResolver.openInputStream(uri)?.use { inputStream ->
                                zipOutputStream.putNextEntry(ZipEntry(fileName))
                                inputStream.copyTo(zipOutputStream)
                                zipOutputStream.closeEntry()
                            }
                        }
                    }

                    val shareIntent: Intent = Intent().apply {
                        action = Intent.ACTION_SEND
                        putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this@PatientDetailActivity, "com.example.meddocsapp.provider", zipFile))
                        type = "application/zip"
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Export Patient Data"))

                } catch (e: IOException) {
                    e.printStackTrace()
                    Toast.makeText(this, "Error exporting data", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }


    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private class FileAdapter(
        private val onFileClicked: (PatientFile) -> Unit,
        private val onDeleteClicked: (PatientFile) -> Unit,
        private val onRenameClicked: (PatientFile) -> Unit,
        private val onShareClicked: (PatientFile) -> Unit
    ) :
        ListAdapter<PatientFile, FileAdapter.FileViewHolder>(FilesDiffCallback()) {

        class FileViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val fileNameTextView: TextView = itemView.findViewById(R.id.file_name_text_view)
            private val fileDetailsTextView: TextView = itemView.findViewById(R.id.file_details_text_view)
            private val fileThumbnail: ImageView = itemView.findViewById(R.id.file_thumbnail)
            private val deleteFileButton: View = itemView.findViewById(R.id.delete_file_button)
            private val renameFileButton: View = itemView.findViewById(R.id.rename_file_button)
            private val shareFileButton: View? = itemView.findViewById(R.id.share_file_button)

            fun bind(
                file: PatientFile,
                onFileClicked: (PatientFile) -> Unit,
                onDeleteClicked: (PatientFile) -> Unit,
                onRenameClicked: (PatientFile) -> Unit,
                onShareClicked: (PatientFile) -> Unit
            ) {
                fileNameTextView.text = file.fileName
                val formattedDate = SimpleDateFormat.getDateInstance().format(Date(file.createdAt))
                fileDetailsTextView.text = buildString {
                    append(android.text.format.Formatter.formatShortFileSize(itemView.context, file.size))
                    append(" · ").append(formattedDate)
                    if (file.remoteId != null) append(" · Backed up")
                }

                // Set thumbnail based on file type
                Glide.with(itemView.context).clear(fileThumbnail)
                when {
                    file.mimeType.startsWith("image/") -> {
                        fileThumbnail.scaleType = ImageView.ScaleType.CENTER_CROP
                        Glide.with(itemView.context)
                            .load(Uri.parse(file.uri))
                            .centerCrop()
                            .into(fileThumbnail)
                    }
                    file.mimeType.startsWith("video/") -> {
                        fileThumbnail.setImageResource(R.drawable.ic_video)
                        fileThumbnail.scaleType = ImageView.ScaleType.CENTER
                    }
                    file.mimeType == "application/pdf" -> {
                        fileThumbnail.setImageResource(R.drawable.ic_pdf)
                        fileThumbnail.scaleType = ImageView.ScaleType.CENTER
                    }
                    file.mimeType.contains("word") || file.mimeType.contains("document") -> {
                        fileThumbnail.setImageResource(R.drawable.ic_doc)
                        fileThumbnail.scaleType = ImageView.ScaleType.CENTER
                    }
                    file.mimeType.contains("presentation") || file.mimeType.contains("powerpoint") -> {
                        fileThumbnail.setImageResource(R.drawable.ic_ppt)
                        fileThumbnail.scaleType = ImageView.ScaleType.CENTER
                    }
                    else -> {
                        fileThumbnail.setImageResource(R.drawable.ic_file)
                        fileThumbnail.scaleType = ImageView.ScaleType.CENTER
                    }
                }

                itemView.setOnClickListener { onFileClicked(file) }
                deleteFileButton.setOnClickListener { onDeleteClicked(file) }
                renameFileButton.setOnClickListener { onRenameClicked(file) }
                shareFileButton?.setOnClickListener { onShareClicked(file) }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FileViewHolder {
            val itemView = LayoutInflater.from(parent.context)
                .inflate(R.layout.file_list_item, parent, false)
            return FileViewHolder(itemView)
        }

        override fun onBindViewHolder(holder: FileViewHolder, position: Int) {
            holder.bind(getItem(position), onFileClicked, onDeleteClicked, onRenameClicked, onShareClicked)
        }

        private class FilesDiffCallback : DiffUtil.ItemCallback<PatientFile>() {
            override fun areItemsTheSame(oldItem: PatientFile, newItem: PatientFile): Boolean {
                return oldItem.id == newItem.id
            }

            override fun areContentsTheSame(oldItem: PatientFile, newItem: PatientFile): Boolean {
                return oldItem == newItem
            }
        }
    }

    companion object {
        const val EXTRA_PATIENT = "com.example.meddocsapp.EXTRA_PATIENT"
        private const val CAMERA_PERMISSION_REQUEST = 100
    }
}
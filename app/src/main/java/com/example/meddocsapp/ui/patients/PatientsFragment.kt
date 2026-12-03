package com.example.meddocsapp.ui.patients

import android.app.Activity
import android.app.DatePickerDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.fragment.app.activityViewModels
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.switchMap
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.meddocsapp.AddEditPatientActivity
import com.example.meddocsapp.AppLogger
import com.example.meddocsapp.AvatarHelper
import com.example.meddocsapp.MedDocsApplication
import com.example.meddocsapp.Patient
import com.example.meddocsapp.PatientDetailActivity
import com.example.meddocsapp.PatientViewModel
import com.example.meddocsapp.PatientViewModelFactory
import com.example.meddocsapp.R
import com.example.meddocsapp.PatientFormat
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Fragment displaying the list of patients with search, filter, and quick actions.
 */
class PatientsFragment : Fragment() {

    companion object {
        private const val TAG = "PatientsFragment"
    }

    private val patientViewModel: PatientViewModel by viewModels {
        PatientViewModelFactory((requireActivity().application as MedDocsApplication).repository)
    }

    private lateinit var patientRecyclerView: RecyclerView
    private lateinit var addPatientFab: ExtendedFloatingActionButton
    private lateinit var emptyStateLayout: LinearLayout
    private lateinit var emptyTitle: TextView
    private lateinit var emptyBody: TextView
    private lateinit var filterChips: ChipGroup
    private lateinit var tagChip: Chip
    private lateinit var patientAdapter: PatientAdapter

    private val filterViewModel: PatientsFilterViewModel by activityViewModels()
    private val currentFilterStatus: String? get() = filterViewModel.status.value
    private var currentTagFilter: String? = null // null = all, or specific tag

    /** Search text; the list observes one switchMap instead of re-subscribing per keystroke. */
    private val query = MutableLiveData("")
    private var latestPatients: List<Patient> = emptyList()

    private val addPatientLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val patient = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                result.data?.getParcelableExtra(AddEditPatientActivity.EXTRA_PATIENT, Patient::class.java)
            } else {
                @Suppress("DEPRECATION")
                result.data?.getParcelableExtra(AddEditPatientActivity.EXTRA_PATIENT)
            }
            patient?.let {
                patientViewModel.insert(it)
                AppLogger.d(TAG, "Patient added: ${it.name}")
            }
        }
    }

    private val editPatientLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val patient = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                result.data?.getParcelableExtra(AddEditPatientActivity.EXTRA_PATIENT, Patient::class.java)
            } else {
                @Suppress("DEPRECATION")
                result.data?.getParcelableExtra(AddEditPatientActivity.EXTRA_PATIENT)
            }
            patient?.let {
                patientViewModel.update(it)
                AppLogger.d(TAG, "Patient updated: ${it.name}")
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val root = inflater.inflate(R.layout.fragment_patients, container, false)
        requireActivity().addMenuProvider(menuProvider, viewLifecycleOwner, Lifecycle.State.RESUMED)

        AppLogger.d(TAG, "onCreateView")

        patientRecyclerView = root.findViewById(R.id.patient_recycler_view)
        addPatientFab = root.findViewById(R.id.add_patient_fab)
        emptyStateLayout = root.findViewById(R.id.empty_state_layout)
        emptyTitle = root.findViewById(R.id.empty_title)
        emptyBody = root.findViewById(R.id.empty_body)
        filterChips = root.findViewById(R.id.filter_chips)
        tagChip = root.findViewById(R.id.tag_chip)

        patientAdapter = PatientAdapter(
            onPatientClicked = { patient ->
                val intent = Intent(requireActivity(), PatientDetailActivity::class.java)
                intent.putExtra(PatientDetailActivity.EXTRA_PATIENT, patient)
                startActivity(intent)
            },
            onPatientLongClicked = { patient, view ->
                showPatientContextMenu(patient, view)
            },
            onQuickDischargeClicked = { patient ->
                showDischargeDialog(patient)
            }
        )
        patientRecyclerView.adapter = patientAdapter
        patientRecyclerView.layoutManager = LinearLayoutManager(requireContext())

        // Collapse FAB on scroll
        patientRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && addPatientFab.isExtended) {
                    addPatientFab.shrink()
                } else if (dy < 0 && !addPatientFab.isExtended) {
                    addPatientFab.extend()
                }
            }
        })

        addPatientFab.setOnClickListener {
            val intent = Intent(requireActivity(), AddEditPatientActivity::class.java)
            addPatientLauncher.launch(intent)
        }

        filterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val status = when (checkedIds.firstOrNull()) {
                R.id.chip_active -> "Active"
                R.id.chip_discharged -> "Discharged"
                else -> null
            }
            if (filterViewModel.status.value != status) filterViewModel.status.value = status
        }
        filterViewModel.status.observe(viewLifecycleOwner) { status ->
            val chipId = when (status) {
                "Active" -> R.id.chip_active
                "Discharged" -> R.id.chip_discharged
                else -> R.id.chip_all
            }
            if (filterChips.checkedChipId != chipId) filterChips.check(chipId)
            refreshList()
        }
        tagChip.setOnCloseIconClickListener { setTagFilter(null) }
        tagChip.isCloseIconVisible = true

        query.switchMap { q ->
            if (q.isBlank()) patientViewModel.allPatients else patientViewModel.searchPatients(q.trim())
        }.observe(viewLifecycleOwner) { patients ->
            latestPatients = patients.orEmpty()
            refreshList()
        }

        return root
    }

    private fun refreshList() {
        val filtered = applyFilter(latestPatients)
        patientAdapter.submitList(filtered)
        updateEmptyState(filtered.isEmpty())
    }

    private fun setTagFilter(tag: String?) {
        currentTagFilter = tag
        tagChip.visibility = if (tag == null) View.GONE else View.VISIBLE
        tagChip.text = tag?.let { "#$it" }
        refreshList()
    }

    private fun applyFilter(patients: List<Patient>): List<Patient> {
        var filteredList = patients

        // Filter by status
        filteredList = when (currentFilterStatus) {
            "Active" -> filteredList.filter { it.status == "Active" }
            "Discharged" -> filteredList.filter { it.status == "Discharged" }
            else -> filteredList
        }

        // Filter by tag
        currentTagFilter?.let { tag ->
            if (tag.isNotEmpty()) {
                filteredList = filteredList.filter { patient ->
                    PatientFormat.parseTags(patient.tags).any { it.equals(tag, ignoreCase = true) }
                }
            }
        }

        // Sort: Active patients first, then by creation date (newest first)
        return filteredList.sortedWith(compareBy<Patient> { it.status != "Active" }
            .thenByDescending { it.createdAt })
    }

    private fun showPatientContextMenu(patient: Patient, view: View) {
        val popup = PopupMenu(requireContext(), view)
        popup.menuInflater.inflate(R.menu.patient_list_item_menu, popup.menu)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_edit_patient -> {
                    val intent = Intent(requireActivity(), AddEditPatientActivity::class.java)
                    intent.putExtra(AddEditPatientActivity.EXTRA_PATIENT, patient)
                    editPatientLauncher.launch(intent)
                    true
                }
                R.id.action_discharge_patient -> {
                    showDischargeDialog(patient)
                    true
                }
                R.id.action_delete_patient -> {
                    AlertDialog.Builder(requireContext())
                        .setTitle("Delete Patient")
                        .setMessage("Move this patient and all their files to recycle bin?")
                        .setPositiveButton("Delete") { _, _ ->
                            patientViewModel.movePatientToRecycleBin(patient)
                            AppLogger.d(TAG, "Patient moved to recycle bin: ${patient.name}")
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun showDischargeDialog(patient: Patient) {
        if (patient.status == "Discharged") {
            AlertDialog.Builder(requireContext())
                .setTitle("Already Discharged")
                .setMessage("This patient is already discharged.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val calendar = Calendar.getInstance()
        val dateFormat = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())

        AlertDialog.Builder(requireContext())
            .setTitle("Discharge Patient")
            .setMessage("Mark ${patient.name} as discharged?\n\nYou can optionally set a discharge date.")
            .setPositiveButton("Discharge Today") { _, _ ->
                patientViewModel.dischargePatient(patient, System.currentTimeMillis())
                AppLogger.d(TAG, "Patient discharged: ${patient.name}")
            }
            .setNeutralButton("Select Date") { _, _ ->
                DatePickerDialog(
                    requireContext(),
                    { _, year, month, dayOfMonth ->
                        calendar.set(year, month, dayOfMonth)
                        patientViewModel.dischargePatient(patient, calendar.timeInMillis)
                        AppLogger.d(TAG, "Patient discharged with date: ${patient.name}")
                    },
                    calendar.get(Calendar.YEAR),
                    calendar.get(Calendar.MONTH),
                    calendar.get(Calendar.DAY_OF_MONTH)
                ).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showHelpDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle("Using MedDocs")
            .setMessage("""
                PATIENTS
                • Tap Add patient to create a record
                • Tap a patient to see their details and documents
                • Long-press a patient to edit, discharge or delete

                SEARCH & FILTER
                • Search by name, bed, patient ID, tag or diagnosis
                • Use the chips to show Active or Discharged patients
                • Use the tag icon to filter by a tag

                DOCUMENTS
                • Add photos, files, voice notes and text notes
                • Compare two images side by side
                • Share documents from other apps into MedDocs

                BACKUP
                • Connect your own Google Drive in Storage & backup
                • Or export a backup file any time
            """.trimIndent())
            .setPositiveButton("Got it!", null)
            .show()
    }

    private fun showTagFilterDialog() {
        // Collect all unique tags from patients
        val allTags = mutableSetOf<String>()
        patientViewModel.allPatients.value?.forEach { patient ->
            allTags.addAll(PatientFormat.parseTags(patient.tags))
        }

        if (allTags.isEmpty()) {
            AlertDialog.Builder(requireContext())
                .setTitle("No Tags Found")
                .setMessage("No patients have tags assigned. Add tags when editing a patient.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val tagArray = allTags.sorted().toTypedArray()
        val options = arrayOf("Clear Tag Filter") + tagArray

        AlertDialog.Builder(requireContext())
            .setTitle("Filter by tag")
            .setItems(options) { _, which ->
                setTagFilter(if (which == 0) null else tagArray[which - 1])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateEmptyState(isEmpty: Boolean) {
        val filtering = query.value.orEmpty().isNotBlank() || currentFilterStatus != null || currentTagFilter != null
        emptyTitle.setText(if (filtering) R.string.patients_no_match_title else R.string.patients_empty_title)
        emptyBody.setText(if (filtering) R.string.patients_no_match_body else R.string.patients_empty_body)
        if (isEmpty) {
            patientRecyclerView.visibility = View.GONE
            emptyStateLayout.visibility = View.VISIBLE
        } else {
            patientRecyclerView.visibility = View.VISIBLE
            emptyStateLayout.visibility = View.GONE
        }
    }

    private val menuProvider = object : MenuProvider {
        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            menuInflater.inflate(R.menu.main_menu, menu)
            val searchItem = menu.findItem(R.id.action_search)
            val searchView = searchItem.actionView as SearchView
            searchView.queryHint = "Name, bed, ID, tag or diagnosis"
            if (!query.value.isNullOrEmpty()) {
                searchItem.expandActionView()
                searchView.setQuery(query.value, false)
            }
            searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(text: String?): Boolean {
                    searchView.clearFocus()
                    return true
                }

                override fun onQueryTextChange(newText: String?): Boolean {
                    if (query.value != newText.orEmpty()) query.value = newText.orEmpty()
                    return true
                }
            })
        }

        override fun onMenuItemSelected(item: MenuItem): Boolean = when (item.itemId) {
            R.id.action_help -> { showHelpDialog(); true }
            R.id.action_filter -> { showTagFilterDialog(); true }
            else -> false
        }
    }

    /**
     * Adapter for displaying patients in a RecyclerView with quick actions.
     */
    private class PatientAdapter(
        private val onPatientClicked: (Patient) -> Unit,
        private val onPatientLongClicked: (Patient, View) -> Unit,
        private val onQuickDischargeClicked: (Patient) -> Unit
    ) : ListAdapter<Patient, PatientAdapter.PatientViewHolder>(PatientsDiffCallback()) {

        class PatientViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val nameTextView: TextView = itemView.findViewById(R.id.patient_name_text_view)
            private val detailsTextView: TextView = itemView.findViewById(R.id.patient_details_text_view)
            private val avatarImage: ImageView = itemView.findViewById(R.id.avatar_image)
            private val statusBadge: TextView = itemView.findViewById(R.id.status_badge)
            private val tagsTextView: TextView = itemView.findViewById(R.id.patient_tags_text_view)

            fun bind(
                patient: Patient,
                onPatientClicked: (Patient) -> Unit,
                onPatientLongClicked: (Patient, View) -> Unit,
                onQuickDischargeClicked: (Patient) -> Unit
            ) {
                // Display name in title case
                nameTextView.text = PatientFormat.titleCase(patient.name)

                detailsTextView.text = PatientFormat.listDetails(patient)

                val tagLine = PatientFormat.tagLine(patient.tags)
                tagsTextView.visibility = if (tagLine.isEmpty()) View.GONE else View.VISIBLE
                tagsTextView.text = tagLine

                // Set avatar based on gender and age
                val avatarRes = AvatarHelper.getAvatarResource(patient.gender, patient.dob)
                com.bumptech.glide.Glide.with(itemView.context)
                    .load(avatarRes)
                    .circleCrop()
                    .into(avatarImage)

                // Set status badge
                statusBadge.text = patient.status
                if (patient.status == "Active") {
                    statusBadge.setBackgroundResource(R.drawable.status_badge_active)
                } else {
                    statusBadge.setBackgroundResource(R.drawable.status_badge_discharged)
                }

                itemView.setOnClickListener { onPatientClicked(patient) }
                itemView.setOnLongClickListener {
                    onPatientLongClicked(patient, itemView)
                    true
                }
            }

        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PatientViewHolder {
            val itemView = LayoutInflater.from(parent.context)
                .inflate(R.layout.patient_list_item, parent, false)
            return PatientViewHolder(itemView)
        }

        override fun onBindViewHolder(holder: PatientViewHolder, position: Int) {
            val currentPatient = getItem(position)
            holder.bind(currentPatient, onPatientClicked, onPatientLongClicked, onQuickDischargeClicked)
        }

        private class PatientsDiffCallback : DiffUtil.ItemCallback<Patient>() {
            override fun areItemsTheSame(oldItem: Patient, newItem: Patient): Boolean {
                return oldItem.id == newItem.id
            }

            override fun areContentsTheSame(oldItem: Patient, newItem: Patient): Boolean {
                return oldItem == newItem
            }
        }
    }
}
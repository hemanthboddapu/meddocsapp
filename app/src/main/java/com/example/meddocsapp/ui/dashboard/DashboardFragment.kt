package com.example.meddocsapp.ui.dashboard

import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bumptech.glide.Glide
import com.example.meddocsapp.AvatarHelper
import com.example.meddocsapp.DeveloperSettingsActivity
import com.example.meddocsapp.MedDocsApplication
import com.example.meddocsapp.Patient
import com.example.meddocsapp.PatientDetailActivity
import com.example.meddocsapp.PatientViewModel
import com.example.meddocsapp.PatientViewModelFactory
import com.example.meddocsapp.PrivacyPolicyActivity
import com.example.meddocsapp.R
import com.example.meddocsapp.RecycleBinActivity
import com.example.meddocsapp.storage.CloudSyncState
import com.example.meddocsapp.ui.patients.PatientsFilterViewModel
import com.example.meddocsapp.ui.storage.StorageActivity
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Home: greeting, storage status, counts and recently added patients. */
class DashboardFragment : Fragment() {

    private val app get() = requireActivity().application as MedDocsApplication

    private val patientViewModel: PatientViewModel by viewModels {
        PatientViewModelFactory((requireActivity().application as MedDocsApplication).repository)
    }
    private val filterViewModel: PatientsFilterViewModel by activityViewModels()

    private val shortDate = SimpleDateFormat("d MMM yyyy", Locale.getDefault())

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_dashboard, container, false)

    override fun onViewCreated(root: View, savedInstanceState: Bundle?) {
        requireActivity().addMenuProvider(menuProvider, viewLifecycleOwner, Lifecycle.State.RESUMED)

        root.findViewById<TextView>(R.id.greeting_text).text = getString(
            when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
                in 5..11 -> R.string.dashboard_greeting_morning
                in 12..16 -> R.string.dashboard_greeting_afternoon
                else -> R.string.dashboard_greeting_evening
            }
        )
        root.findViewById<TextView>(R.id.date_text).text =
            SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date())

        val total = root.findViewById<TextView>(R.id.total_patients_text_view)
        val active = root.findViewById<TextView>(R.id.active_patients_text_view)
        val discharged = root.findViewById<TextView>(R.id.discharged_patients_text_view)
        val files = root.findViewById<TextView>(R.id.total_files_text_view)
        val recent = root.findViewById<LinearLayout>(R.id.recent_patients_container)

        root.findViewById<View>(R.id.total_card).setOnClickListener { openPatients(null) }
        root.findViewById<View>(R.id.active_card).setOnClickListener { openPatients("Active") }
        root.findViewById<View>(R.id.discharged_card).setOnClickListener { openPatients("Discharged") }
        root.findViewById<View>(R.id.see_all_button).setOnClickListener { openPatients(null) }
        root.findViewById<View>(R.id.files_card).setOnClickListener { openPatients(null) }
        root.findViewById<View>(R.id.storage_card).setOnClickListener {
            startActivity(Intent(requireContext(), StorageActivity::class.java))
        }

        patientViewModel.allPatients.observe(viewLifecycleOwner) { patients ->
            total.text = patients.size.toString()
            active.text = patients.count { it.status == "Active" }.toString()
            discharged.text = patients.count { it.status == "Discharged" }.toString()
            renderRecent(recent, patients)
        }
        patientViewModel.fileCount.observe(viewLifecycleOwner) { files.text = it.toString() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.cloudSync.state.combine(app.repository.unsyncedFileCount) { s, p -> s to p }
                    .collect { (s, pending) -> renderStorage(root, s, pending) }
            }
        }
    }

    private fun renderStorage(root: View, s: CloudSyncState, pending: Int) {
        val card = root.findViewById<MaterialCardView>(R.id.storage_card)
        val icon = root.findViewById<ImageView>(R.id.storage_icon)
        val title = root.findViewById<TextView>(R.id.storage_title)
        val subtitle = root.findViewById<TextView>(R.id.storage_subtitle)

        data class Look(val icon: Int, val bg: Int, val title: String, val subtitle: String)
        val look = when {
            !s.connected -> Look(R.drawable.ic_cloud_off, R.color.statusWarningContainer,
                "Only on this phone", "Back up to your own Google Drive")
            s.needsReauth -> Look(R.drawable.ic_warning, R.color.statusWarningContainer,
                "Backup paused", "Sign in to ${s.providerName} again")
            s.conflict != null -> Look(R.drawable.ic_warning, R.color.statusWarningContainer,
                "Backup paused", "Choose which records to keep")
            s.running -> Look(R.drawable.ic_sync, R.color.md_primaryContainer,
                "Syncing to ${s.providerName}", s.progress ?: "Uploading…")
            pending > 0 -> Look(R.drawable.ic_sync, R.color.md_primaryContainer,
                "Backing up to ${s.providerName}",
                "$pending ${if (pending == 1) "document" else "documents"} waiting" +
                    if (s.wifiOnly) " for Wi‑Fi" else "")
            s.error != null -> Look(R.drawable.ic_cloud_off, R.color.statusWarningContainer,
                "Backup delayed", s.error)
            else -> Look(R.drawable.ic_cloud_done, R.color.md_primaryContainer,
                "Backed up to ${s.providerName}",
                if (s.lastSyncAt > 0) "Synced ${DateUtils.getRelativeTimeSpanString(s.lastSyncAt)}" else "Connected")
        }
        card.setCardBackgroundColor(ContextCompat.getColor(requireContext(), look.bg))
        icon.setImageResource(look.icon)
        title.text = look.title
        subtitle.text = look.subtitle
    }

    private fun renderRecent(container: LinearLayout, patients: List<Patient>) {
        container.removeAllViews()
        val recent = patients.sortedByDescending { it.createdAt }.take(5)
        if (recent.isEmpty()) {
            container.addView(TextView(requireContext()).apply {
                text = getString(R.string.dashboard_no_patients)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setTextColor(ContextCompat.getColor(context, R.color.textSecondary))
                val pad = (16 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
            })
            return
        }
        recent.forEach { patient ->
            val row = layoutInflater.inflate(R.layout.item_recent_patient, container, false)
            row.findViewById<TextView>(R.id.recent_patient_name).text = patient.name
            row.findViewById<TextView>(R.id.recent_patient_details).text = buildString {
                append("Bed ${patient.bedNumber}")
                patient.admissionDate?.let { append(" · Admitted ${shortDate.format(Date(it))}") }
                    ?: append(" · Added ${shortDate.format(Date(patient.createdAt))}")
            }
            row.findViewById<TextView>(R.id.recent_patient_status).apply {
                text = patient.status
                setBackgroundResource(
                    if (patient.status == "Active") R.drawable.status_badge_active else R.drawable.status_badge_discharged
                )
            }
            Glide.with(this).load(AvatarHelper.getAvatarResource(patient.gender, patient.dob)).circleCrop()
                .into(row.findViewById(R.id.recent_patient_avatar))
            row.setOnClickListener {
                startActivity(Intent(requireContext(), PatientDetailActivity::class.java)
                    .putExtra(PatientDetailActivity.EXTRA_PATIENT, patient))
            }
            container.addView(row)
        }
    }

    private fun openPatients(status: String?) {
        filterViewModel.status.value = status
        requireActivity().findViewById<BottomNavigationView>(R.id.nav_view).selectedItemId = R.id.navigation_patients
    }

    private val menuProvider = object : MenuProvider {
        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            menuInflater.inflate(R.menu.dashboard_menu, menu)
        }

        override fun onMenuItemSelected(item: MenuItem): Boolean {
            val target = when (item.itemId) {
                R.id.action_backup -> StorageActivity::class.java
                R.id.action_recycle_bin -> RecycleBinActivity::class.java
                R.id.action_privacy_policy -> PrivacyPolicyActivity::class.java
                R.id.action_developer_settings -> DeveloperSettingsActivity::class.java
                else -> return false
            }
            startActivity(Intent(requireContext(), target))
            return true
        }
    }
}

package com.example.meddocsapp.ui.patients

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel

/** Activity-scoped filter so the dashboard tiles can open the patient list pre-filtered. */
class PatientsFilterViewModel : ViewModel() {
    /** null = all, "Active", or "Discharged" */
    val status = MutableLiveData<String?>(null)
}

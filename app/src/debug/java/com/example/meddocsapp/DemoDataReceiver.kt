package com.example.meddocsapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * DEBUG ONLY. Seeds fictional demo patients for QA and store screenshots.
 * All names and data are invented.
 */
class DemoDataReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext as MedDocsApplication
        CoroutineScope(Dispatchers.IO).launch {
            try {
                seed(app)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun seed(app: MedDocsApplication) {
        val repo = app.repository
        val day = 24 * 60 * 60 * 1000L
        val now = System.currentTimeMillis()
        data class Demo(val p: Patient, val docs: List<String>)
        val demos = listOf(
            Demo(Patient(patientIdNumber = "MRN-20431", name = "Ananya Rao", bedNumber = "ICU-04", status = "Active",
                gender = "Female", dob = "54", problem = "Community-acquired pneumonia", admissionDate = now - 2 * day,
                tags = "pulmonology,icu", createdAt = now - 2 * day), listOf("Chest X-ray", "CBC report", "ABG")),
            Demo(Patient(patientIdNumber = "MRN-20418", name = "Michael Chen", bedNumber = "W2-11", status = "Active",
                gender = "Male", dob = "67", problem = "NSTEMI, post angioplasty", admissionDate = now - 4 * day,
                tags = "cardiology", createdAt = now - 4 * day), listOf("ECG", "Echo report")),
            Demo(Patient(patientIdNumber = "MRN-20407", name = "Fatima Khan", bedNumber = "W3-02", status = "Active",
                gender = "Female", dob = "31", problem = "Gestational diabetes", admissionDate = now - 1 * day,
                tags = "obstetrics,diabetes", createdAt = now - 1 * day), listOf("OGTT results")),
            Demo(Patient(patientIdNumber = "MRN-20395", name = "Arjun Mehta", bedNumber = "W1-08", status = "Active",
                gender = "Male", dob = "12", problem = "Acute appendicitis", admissionDate = now - 3 * day,
                tags = "surgery,paediatrics", createdAt = now - 3 * day), listOf("USG abdomen")),
            Demo(Patient(patientIdNumber = "MRN-20377", name = "Grace Okafor", bedNumber = "W2-05", status = "Discharged",
                gender = "Female", dob = "72", problem = "Hip fracture, ORIF", admissionDate = now - 12 * day,
                dischargeDate = now - 2 * day, tags = "orthopaedics", createdAt = now - 12 * day), listOf("Pelvis X-ray", "Discharge summary")),
            Demo(Patient(patientIdNumber = "MRN-20352", name = "Robert Silva", bedNumber = "W4-01", status = "Discharged",
                gender = "Male", dob = "45", problem = "Diabetic foot ulcer", admissionDate = now - 20 * day,
                dischargeDate = now - 9 * day, tags = "diabetes,wound-care", createdAt = now - 20 * day), listOf("Wound photo")),
        )
        demos.forEach { demo ->
            val id = repo.insert(demo.p)
            demo.docs.forEachIndexed { i, title ->
                val file = File(app.filesDir, "demo_${id}_$i.jpg")
                renderDoc(title, demo.p.name, i).compress(Bitmap.CompressFormat.JPEG, 88, file.outputStream())
                repo.insertFile(PatientFile(patientId = id, uri = Uri.fromFile(file).toString(), mimeType = "image/jpeg",
                    fileName = "$title.jpg", size = file.length(), createdAt = demo.p.createdAt + (i + 1) * 3_600_000L))
            }
        }
    }

    /** Draw a plausible-looking scan or report so screenshots have real thumbnails. */
    private fun renderDoc(title: String, patient: String, variant: Int): Bitmap {
        val w = 900; val h = 1200
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (title.contains("X-ray") || title.contains("USG") || title.contains("Echo")) {
            c.drawColor(Color.BLACK)
            p.shader = RadialGradient(w / 2f, h / 2.2f, w * 0.55f, Color.rgb(170, 175, 180), Color.BLACK, Shader.TileMode.CLAMP)
            c.drawOval(w * 0.12f, h * 0.12f, w * 0.88f, h * 0.82f, p)
            p.shader = null; p.color = Color.argb(140, 230, 230, 230); p.strokeWidth = 10f
            for (i in 0..6) c.drawLine(w * 0.2f, h * (0.25f + i * 0.07f), w * 0.8f, h * (0.28f + i * 0.07f), p)
            p.color = Color.WHITE; p.textSize = 34f
            c.drawText("$title · ${patient.uppercase()}", 40f, h - 50f, p)
        } else if (title.contains("photo")) {
            p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.rgb(222, 180, 160), Color.rgb(160, 110, 95), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.shader = null; p.color = Color.rgb(150, 60, 60)
            c.drawOval(w * 0.35f, h * 0.4f, w * 0.65f, h * 0.55f, p)
        } else {
            c.drawColor(Color.WHITE)
            p.color = Color.rgb(0, 105, 110); c.drawRect(0f, 0f, w.toFloat(), 130f, p)
            p.color = Color.WHITE; p.textSize = 48f; p.isFakeBoldText = true
            c.drawText(title.uppercase(), 40f, 85f, p)
            p.isFakeBoldText = false; p.color = Color.DKGRAY; p.textSize = 30f
            c.drawText("Patient: $patient", 40f, 200f, p)
            val rows = listOf("Haemoglobin" to "11.8 g/dL", "WBC" to "13.2 ×10⁹/L", "Platelets" to "245 ×10⁹/L",
                "Sodium" to "137 mmol/L", "Potassium" to "4.1 mmol/L", "Creatinine" to "0.9 mg/dL", "Glucose" to "${142 + variant * 9} mg/dL")
            rows.forEachIndexed { i, (k, v) ->
                val y = 300f + i * 90f
                p.color = if (i % 2 == 0) Color.rgb(240, 246, 246) else Color.WHITE
                c.drawRect(30f, y - 55f, w - 30f, y + 30f, p)
                p.color = Color.DKGRAY; c.drawText(k, 50f, y, p); c.drawText(v, w - 330f, y, p)
            }
        }
        return bmp
    }
}

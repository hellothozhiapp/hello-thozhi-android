package com.hellothozhi.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FirebaseApp.initializeApp(this)

        setContent {
            MaterialTheme {
                HelloThozhiApp()
            }
        }
    }
}

// STAFF DATA
data class Staff(
    val id: String = "",
    val name: String = "",
    val photoUrl: String = "",
    val status: String = "OFFLINE",
    val languages: List<String> = emptyList(),
    val intro: String = "",
    val lifetimeCompletedMinutes: Long = 0
)

// FIRESTORE REPOSITORY
class ThozhiRepository(
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    suspend fun isAdmin(phone: String?): Boolean {
        if (phone.isNullOrBlank()) return false
        return try {
            val doc = db.collection("admins")
                .document(phone.trim())
                .get(com.google.firebase.firestore.Source.SERVER)
                .await()
            doc.exists() && doc.getBoolean("active") == true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun getVisibleStaff(): List<Staff> {
        return getAllStaff().filter {
            it.status == "ONLINE" || it.status == "BUSY"
        }
    }

    suspend fun getAllStaff(): List<Staff> {
        val snapshot = db.collection("staff")
            .get(com.google.firebase.firestore.Source.SERVER)
            .await()

        return snapshot.documents.map { doc ->
            val status = doc.get("status")
                ?.toString()
                ?.trim()
                ?.uppercase()
                ?: "OFFLINE"

            val languages = (doc.get("languages") as? List<*>)
                ?.mapNotNull { it?.toString() }
                ?: emptyList()

            Staff(
                id = doc.id,
                name = doc.get("name")?.toString() ?: "",
                photoUrl = doc.get("photoUrl")?.toString() ?: "",
                status = status,
                languages = languages,
                intro = doc.get("intro")?.toString() ?: "",
                lifetimeCompletedMinutes =
                    (doc.get("lifetimeCompletedMinutes") as? Number)?.toLong() ?: 0L
            )
        }.sortedWith(
            compareBy<Staff> {
                when (it.status) {
                    "ONLINE" -> 0
                    "BUSY" -> 1
                    else -> 2
                }
            }.thenBy { it.name }
        )
    }

    suspend fun addStaff(
        name: String,
        languages: List<String>,
        intro: String,
        status: String
    ) {
        val data = hashMapOf(
            "name" to name.trim(),
            "languages" to languages,
            "intro" to intro.trim(),
            "status" to status,
            "photoUrl" to "",
            "lifetimeCompletedMinutes" to 0L
        )
        db.collection("staff").add(data).await()
    }

    suspend fun updateStaffStatus(staffId: String, status: String) {
        db.collection("staff")
            .document(staffId)
            .update("status", status)
            .await()
    }

    suspend fun deleteStaff(staffId: String) {
        db.collection("staff")
            .document(staffId)
            .delete()
            .await()
    }
}

// OTP AUTHENTICATION
class OtpAuth {
    private val auth = FirebaseAuth.getInstance()

    fun requestOtp(
        activity: android.app.Activity,
        phoneE164: String,
        onCodeSent: (String) -> Unit,
        onFailure: (String) -> Unit,
        onAutoVerified: () -> Unit
    ) {
        val options = PhoneAuthOptions.newBuilder(auth)
            .setPhoneNumber(phoneE164)
            .setTimeout(60L, TimeUnit.SECONDS)
            .setActivity(activity)
            .setCallbacks(
                object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {

                    override fun onVerificationCompleted(
                        credential: PhoneAuthCredential
                    ) {
                        auth.signInWithCredential(credential)
                            .addOnSuccessListener {
                                onAutoVerified()
                            }
                            .addOnFailureListener { error ->
                                onFailure(error.message ?: "Login failed")
                            }
                    }

                    override fun onVerificationFailed(e: FirebaseException) {
                        onFailure(e.message ?: "OTP failed")
                    }

                    override fun onCodeSent(
                        id: String,
                        token: PhoneAuthProvider.ForceResendingToken
                    ) {
                        onCodeSent(id)
                    }
                }
            )
            .build()

        PhoneAuthProvider.verifyPhoneNumber(options)
    }

    suspend fun verifyOtp(verificationId: String, code: String) {
        val credential =
            PhoneAuthProvider.getCredential(verificationId, code)

        auth.signInWithCredential(credential).await()
    }
}

// MAIN APP
@Composable
fun HelloThozhiApp() {
    val auth = remember { FirebaseAuth.getInstance() }

    var signedIn by remember {
        mutableStateOf(auth.currentUser != null)
    }

    if (!signedIn) {
        PhoneOtpLogin(
            onSignedIn = { signedIn = true }
        )
    } else {
        StaffDirectory(
            onSignOut = {
                auth.signOut()
                signedIn = false
            }
        )
    }
}

// PHONE OTP LOGIN
@Composable
fun PhoneOtpLogin(onSignedIn: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? android.app.Activity
    val auth = remember { OtpAuth() }
    val scope = rememberCoroutineScope()

    var phone by remember { mutableStateOf("+91") }
    var otp by remember { mutableStateOf("") }
    var verificationId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "HELLO THOZHI",
            style = MaterialTheme.typography.headlineMedium
        )

        Spacer(Modifier.height(8.dp))
        Text("உங்கள் மொபைல் எண்ணை உள்ளிட்டு தொடரவும்")
        Spacer(Modifier.height(24.dp))

        OutlinedTextField(
            value = phone,
            onValueChange = { phone = it },
            label = { Text("Mobile number (+91...)") },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Phone
            ),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (verificationId != null) {
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = otp,
                onValueChange = {
                    otp = it.filter(Char::isDigit).take(6)
                },
                label = { Text("6-digit OTP") },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number
                ),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(Modifier.height(16.dp))

        Button(
            enabled = !busy && (
                if (verificationId == null)
                    phone.filter { it.isDigit() }.length == 12
                else
                    otp.length == 6
            ),
            onClick = {
                busy = true
                message = null

                if (verificationId == null) {
                    if (activity == null) {
                        busy = false
                        message =
                            "Please open the app on an Android device."
                    } else {
                        auth.requestOtp(
                            activity = activity,
                            phoneE164 = phone.trim(),
                            onCodeSent = { id ->
                                verificationId = id
                                busy = false
                                message =
                                    "OTP அனுப்பப்பட்டது. SMS-ல் வந்த குறியீட்டை உள்ளிடுங்கள்."
                            },
                            onFailure = { error ->
                                busy = false
                                message = error
                            },
                            onAutoVerified = {
                                busy = false
                                onSignedIn()
                            }
                        )
                    }
                } else {
                    val id = verificationId!!

                    scope.launch {
                        try {
                            auth.verifyOtp(id, otp)
                            onSignedIn()
                        } catch (e: Exception) {
                            message = e.localizedMessage
                                ?: "OTP சரிபார்க்க முடியவில்லை."
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
            } else {
                Text(
                    if (verificationId == null)
                        "Send OTP"
                    else
                        "Verify OTP"
                )
            }
        }

        message?.let {
            Spacer(Modifier.height(12.dp))
            Text(
                it,
                color = MaterialTheme.colorScheme.error
            )
        }

        TextButton(
            onClick = {
                verificationId = null
                otp = ""
                message = null
            }
        ) {
            Text("Change mobile number")
        }

        Spacer(Modifier.height(12.dp))

        Text(
            "தொடர்வதன் மூலம் HELLO THOZHI சேவை விதிமுறைகள் மற்றும் தனியுரிமைக் கொள்கையை ஏற்கிறீர்கள்.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

// STAFF DIRECTORY + CUSTOMER WALLET + ADMIN ACCESS
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StaffDirectory(onSignOut: () -> Unit) {

    val repo = remember { ThozhiRepository() }
    val currentPhone = remember { FirebaseAuth.getInstance().currentUser?.phoneNumber }

    var isAdmin by remember { mutableStateOf(false) }
    var showAdmin by remember { mutableStateOf(false) }

    var staff by remember {
        mutableStateOf<List<Staff>>(emptyList())
    }

    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<Staff?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }

    // CUSTOMER WALLET STATE
    var showRecharge by remember { mutableStateOf(false) }

    LaunchedEffect(currentPhone) {
        isAdmin = repo.isAdmin(currentPhone)
    }

    LaunchedEffect(refreshKey) {
        loading = true
        error = null

        try {
            staff = repo.getVisibleStaff()
        } catch (e: Exception) {
            error = e.toString()
            staff = emptyList()
        } finally {
            loading = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "HELLO THOZHI",
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                actions = {
                    if (isAdmin) {
                        TextButton(
                            onClick = {
                                showAdmin = !showAdmin
                                selected = null
                                if (!showAdmin) refreshKey++
                            }
                        ) {
                            Text(if (showAdmin) "Home" else "Admin")
                        }
                    }
                    TextButton(onClick = onSignOut) {
                        Text("Sign out")
                    }
                }
            )
        }
    ) { padding ->

        if (showAdmin && isAdmin) {
            Box(modifier = Modifier.padding(padding)) {
                AdminPanel(
                    repo = repo,
                    onBack = {
                        showAdmin = false
                        refreshKey++
                    }
                )
            }
        } else if (selected != null) {
            Box(modifier = Modifier.padding(padding)) {
                StaffProfile(
                    staff = selected!!,
                    onBack = { selected = null }
                )
            }
        } else {

            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .padding(16.dp)
            ) {

                // CUSTOMER WALLET
                Text(
                    "Welcome to HELLO THOZHI",
                    style = MaterialTheme.typography.headlineSmall
                )

                Card(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("My Wallet")
                            Text(
                                "0 Coins",
                                style = MaterialTheme.typography.headlineMedium
                            )
                            Text("Recharge and enjoy voice calls")
                        }

                        Button(
                            onClick = { showRecharge = true }
                        ) {
                            Text("Recharge")
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (showRecharge) {
                    AlertDialog(
                        onDismissRequest = { showRecharge = false },
                        title = {
                            Text("Recharge Packages")
                        },
                        text = {
                            Column(
                                modifier = Modifier
                                    .heightIn(max = 400.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                val packages = listOf(
                                    "₹50 - 900 Coins",
                                    "₹75 - 1,350 Coins",
                                    "₹100 - 1,800 Coins",
                                    "₹125 - 2,250 Coins",
                                    "₹150 - 2,700 Coins",
                                    "₹200 - 3,600 Coins",
                                    "₹250 - 4,500 Coins",
                                    "₹500 - 9,000 Coins",
                                    "₹1,000 - 18,000 Coins"
                                )

                                packages.forEach { packageItem ->
                                    OutlinedButton(
                                        onClick = { },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp),
                                        enabled = false
                                    ) {
                                        Text(packageItem)
                                    }
                                }

                                Text(
                                    "Payment setup pending",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(
                                onClick = { showRecharge = false }
                            ) {
                                Text("Close")
                            }
                        }
                    )
                }

                Text(
                    "Available Thozhi",
                    style = MaterialTheme.typography.headlineSmall
                )

                val online = staff.filter {
                    it.status == "ONLINE"
                }

                val busy = staff.filter {
                    it.status == "BUSY"
                }

                TextButton(
                    onClick = {
                        refreshKey++
                    },
                    enabled = !loading
                ) {
                    Text("Refresh")
                }

                Spacer(Modifier.height(12.dp))

                if (loading) {
                    CircularProgressIndicator()
                }

                error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (
                        !loading &&
                        error == null &&
                        online.isEmpty() &&
                        busy.isEmpty()
                    ) {
                        item {
                            Text(
                                "No Thozhi available. Please try Refresh."
                     )
                        }
                    }

                    if (online.isNotEmpty()) {
                        item {
                            Text(
                                "Online now",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                    }

                    items(online, key = { it.id }) { item ->
                        StaffCard(
                            staff = item,
                            onClick = {
                                selected = item.copy(
                                    status = "ONLINE"
                                )
                            },
                            canCall = true
                        )
                    }

                    if (busy.isNotEmpty()) {
                        item {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Busy now",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }

                        items(busy, key = { it.id }) { item ->
                            StaffCard(
                                staff = item,
                                onClick = { selected = item },
                                canCall = false
                            )
                        }
                    }
                }
            }
        }
    }
}

// ADMIN PANEL
@Composable
fun AdminPanel(
    repo: ThozhiRepository,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()

    var allStaff by remember { mutableStateOf<List<Staff>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }

    LaunchedEffect(refreshKey) {
        loading = true
        error = null
        try {
            allStaff = repo.getAllStaff()
        } catch (e: Exception) {
            error = e.localizedMessage ?: "Failed to load staff"
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Admin Panel",
                style = MaterialTheme.typography.headlineSmall
            )
            Button(onClick = { showAddDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("Add Staff")
            }
        }

        Spacer(Modifier.height(8.dp))

        if (loading) {
            CircularProgressIndicator()
        }

        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(allStaff, key = { it.id }) { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    item.name,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    "Status: ${item.status}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        try {
                                            repo.deleteStaff(item.id)
                                            refreshKey++
                                        } catch (e: Exception) {
                                            error = e.localizedMessage
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Delete"
                                )
                            }
                        }

                        Spacer(Modifier.height(8.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("ONLINE", "BUSY", "OFFLINE").forEach { st ->
                                val isCurrent = item.status == st
                                if (isCurrent) {
                                    Button(
                                        onClick = { },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(st, style = MaterialTheme.typography.labelSmall)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                try {
                                                    repo.updateStaffStatus(item.id, st)
                                                    refreshKey++
                                                } catch (e: Exception) {
                                                    error = e.localizedMessage
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(st, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        var name by remember { mutableStateOf("") }
        var languagesText by remember { mutableStateOf("Tamil") }
        var intro by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("ONLINE") }
        var saving by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!saving) showAddDialog = false },
            title = { Text("Add New Staff") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = languagesText,
                        onValueChange = { languagesText = it },
                        label = { Text("Languages (comma separated)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = intro,
                        onValueChange = { intro = it },
                        label = { Text("About / Intro") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("ONLINE", "BUSY", "OFFLINE").forEach { st ->
                            FilterChip(
                                selected = status == st,
                                onClick = { status = st },
                                label = { Text(st) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !saving && name.isNotBlank(),
                    onClick = {
                        saving = true
                        scope.launch {
                            try {
                                val langs = languagesText
                                    .split(",")
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                repo.addStaff(name, langs, intro, status)
                                showAddDialog = false
                                refreshKey++
                            } catch (e: Exception) {
                                error = e.localizedMessage
                            } finally {
                                saving = false
                            }
                        }
                    }
                ) {
                    Text(if (saving) "Saving..." else "Save")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !saving,
                    onClick = { showAddDialog = false }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

// STAFF CARD
@Composable
fun StaffCard(
    staff: Staff,
    onClick: () -> Unit,
    canCall: Boolean
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Person,
                contentDescription = null,
                modifier = Modifier.size(42.dp)
            )

            Spacer(Modifier.width(12.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    staff.name,
                    style = MaterialTheme.typography.titleMedium
                )

                Text(
                    "${staff.lifetimeCompletedMinutes} completed call minutes"
                )

                Text(
                    if (canCall) "Online" else "Busy",
                    color = if (canCall)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.tertiary
                )
            }

            if (canCall) {
                FilledTonalButton(onClick = onClick) {
                    Icon(
                        Icons.Default.Call,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Profile")
                }
            } else {
                FilledTonalButton(
                    onClick = onClick
                ) {
                    Icon(
                        Icons.Default.Person,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Profile")
                }
            }
        }
    }
}

// STAFF PROFILE
@Composable
fun StaffProfile(
    staff: Staff,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        TextButton(onClick = onBack) {
            Text("← Back")
        }

        Icon(
            Icons.Default.Person,
            contentDescription = null,
            modifier = Modifier.size(80.dp)
        )

        Text(
            staff.name,
            style = MaterialTheme.typography.headlineMedium
        )

        Text(
            if (staff.status == "ONLINE") "Online" else "Busy",
            color = if (staff.status == "ONLINE")
                MaterialTheme.colorScheme.primary
            else
                MaterialTheme.colorScheme.tertiary
        )

        Text("Languages: ${staff.languages.joinToString()}")

        Text("About: ${staff.intro}")

        Text(
            "${staff.lifetimeCompletedMinutes} completed call minutes"
        )

        Button(
            onClick = { },
            enabled = staff.status == "ONLINE",
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                Icons.Default.Call,
                contentDescription = null
            )
            Spacer(Modifier.width(8.dp))
            Text("Start voice call")
        }

        Text(
            "Voice call service setup pending",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

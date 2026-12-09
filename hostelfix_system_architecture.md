# HostelFix — System Architecture (`ARCHITECTURE.md`)

**Package:** `com.example.hostelfix`  
**Platform:** Android (Kotlin, Jetpack Compose, Material 3)  
**Architecture Pattern:** Offline-First MVVM (Model–View–ViewModel) with Unidirectional Data Flow (UDF)  
**Primary Cloud Region:** Firebase Realtime Database (`asia-southeast1`)

---

## 1. High-Level MVVM & Data Flow Diagram

```mermaid
flowchart TD
    subgraph View ["View Layer (Jetpack Compose / Material 3)"]
        UI_Auth["Login / Registration Screen"]
        UI_Student["Student Dashboard & Lodge Complaint"]
        UI_Profile["Profile Details (Google Linking)"]
        UI_Warden["Warden Triage Dashboard"]
        UI_Buddy["HostelBuddy Assistant"]
    end

    subgraph VM ["ViewModel Layer (State Holders)"]
        VM_Main["App / Feature ViewModels<br/>• Exposes StateFlow&lt;UiState&gt;<br/>• Emits SharedFlow&lt;UiEvent&gt;<br/>• Validates 1-Hour Retraction Rule"]
    end

    subgraph Repo ["Repository Layer (Single Source of Truth Coordinator)"]
        Repo_Core["HostelFixRepository<br/>• Coordinates Room & Firebase RTDB<br/>• Legacy Profile Node Backfill<br/>• Bounded Network Timeouts"]
    end

    subgraph Data ["Model & Data Sources"]
        Room["Local Persistence (AndroidX Room / SQLite)<br/>• Student & Complaint Entities<br/>• Reactive Flow DAOs"]
        Firebase["Cloud Sync (Firebase Realtime Database)<br/>• Region: asia-southeast1<br/>• Nodes: /students, /complaints"]
        CredMgr["Authentication (GoogleAuthHelper)<br/>• Android Credential Manager API<br/>• Google ID Token / Email Binding"]
    end

    UI_Auth & UI_Student & UI_Profile & UI_Warden & UI_Buddy -->|User Intents / Actions| VM_Main
    VM_Main -->|StateFlow / Recomposition| UI_Auth & UI_Student & UI_Profile & UI_Warden & UI_Buddy

    VM_Main -->|Suspend Calls| Repo_Core
    UI_Profile -->|Pick Google Account| CredMgr
    CredMgr -->|Verified Google Email & Token| VM_Main

    Repo_Core -->|Immediate Local Read/Write| Room
    Room -->|Reactive Flow&lt;List&gt;| Repo_Core
    Repo_Core <-->|Async Sync & ValueEventListeners| Firebase
```

---

## 2. Architectural Layer Breakdown

### 2.1 View Layer (Jetpack Compose & Material 3)
* **Components:** `MainActivity`, Login/Registration screens, Student Dashboard, Lodge Complaint form, Profile Details screen, Warden Dashboard, and the integrated HostelBuddy assistant.
* **Responsibilities:**
  * Observes immutable UI state exposed by the `ViewModel` via `collectAsState()` / `collectAsStateWithLifecycle()`.
  * Remains stateless and declarative—never directly queries SQLite/Room or Firebase Realtime Database.
  * Delegates user interactions (filing a complaint, deleting a ticket within 1 hour, updating ticket status, linking a Google account) upward as events/callbacks.

### 2.2 ViewModel Layer
* **Components:** Feature/App `ViewModel` classes operating within `viewModelScope`.
* **Responsibilities:**
  * Holds screen state in `StateFlow<UiState>` and one-off UI notifications (toasts, navigation triggers, validation errors) in `SharedFlow<UiEvent>`.
  * Enforces domain business rules before dispatching writes:
    * **Category Validation:** Ensures tickets are tagged under **Maintenance** or **Academical**.
    * **1-Hour Retraction Rule:** Verifies `currentTime - createdAt <= 3_600_000L` before allowing students to delete an accidental filing.
    * **Role Access:** Separates student workflows (registration number login) from warden administrative triage.

### 2.3 Repository Layer (Single Source of Truth)
* **Components:** `HostelFixRepository` (mediating between local DAOs and remote Firebase references).
* **Responsibilities:**
  * Implements an **offline-first** strategy where **Room** is the authoritative local source of truth for UI rendering.
  * Wraps remote Firebase calls in bounded coroutine timeouts (`withTimeoutOrNull`) so intermittent or slow campus Wi-Fi never blocks UI responsiveness.
  * Performs automatic **legacy profile backfill** during login if a student record exists locally or in an older schema without a populated `/students/<regNo>/profile` node.

### 2.4 Model & Data Sources
* **Local Persistence (AndroidX Room):** Stores normalized `Student` and `Complaint` entities on-device. DAOs expose Kotlin `Flow` streams so any local insert, update, or deletion immediately propagates to the UI.
* **Remote Cloud Sync (Firebase Realtime Database — `asia-southeast1`):** Synchronizes complaint records (`Open`, `In Progress`, `Resolved`) and student profiles across student and warden devices in real time.
* **Identity & Account Linking (`GoogleAuthHelper`):** Uses Android's **Credential Manager** API (`GetGoogleIdOption`) to retrieve Google ID credentials and associate verified Google emails/avatars with a student's university registration profile.

---

## 3. Offline-First Synchronization Sequence

```mermaid
sequenceDiagram
    actor Student
    participant UI as Compose UI
    participant VM as ViewModel
    participant Repo as HostelFixRepository
    participant Room as Room DB (Local)
    participant FB as Firebase RTDB (asia-southeast1)

    Student->>UI: Submit New Complaint (Maintenance / Academical)
    UI->>VM: onSubmitComplaint(title, category, desc)
    VM->>VM: Validate inputs & attach timestamp
    VM->>Repo: createComplaint(complaint)

    rect rgb(235, 245, 255)
        Note over Repo,Room: Step 1: Immediate Offline-First Commit
        Repo->>Room: insert(complaint.copy(syncPending = true))
        Room-->>UI: Flow emits updated list (Instant UI feedback)
    end

    rect rgb(235, 255, 240)
        Note over Repo,FB: Step 2: Asynchronous Cloud Synchronization
        Repo->>FB: setValue(/complaints/{id}, payload) [withTimeoutOrNull]
        alt Network Available
            FB-->>Repo: Write Acknowledged
            Repo->>Room: markSynced(id)
        else Offline / Timeout
            Note over Repo: Remains queued in Room; syncs when connection restores
        end
    end
```

---

## 4. Google Account Linking Flow (Credential Manager)

1. **Trigger:** From **Profile Details**, the student taps **Link Google Account**.
2. **Credential Request:** `GoogleAuthHelper` invokes Android's `CredentialManager.getCredential()` configured with the Web Client ID from `google-services.json`.
3. **Verification:** Upon user selection, `GoogleIdTokenCredential.createFrom()` extracts the verified email, display name, and profile photo URI.
4. **Persistence:** The `ViewModel` passes the linked Google metadata to the Repository, which updates the local Room `Student` row and syncs `/students/<regNo>/profile` in Firebase Realtime Database (`asia-southeast1`).
5. **Signing Alignment:** Both local debug/release keystore SHA-1 fingerprints and the Google Play App Signing SHA-1 certificate fingerprint are registered in Firebase Console so Google Sign-In succeeds across local builds and Play Store distributions.

---

## 5. Firebase Realtime Database Schema Overview

```text
hostelfix-app-74692-default-rtdb (asia-southeast1)
├── students/
│   └── <registrationNumber>/               # e.g., "12410620"
│       └── profile/
│           ├── regNo: String
│           ├── name: String
│           ├── hostel: String
│           ├── room: String
│           ├── department: String
│           ├── phone: String
│           ├── linkedEmail: String?        # Populated via Credential Manager
│           └── photoUrl: String?
└── complaints/
    └── <complaintId>/
        ├── id: String
        ├── studentRegNo: String
        ├── studentName: String
        ├── hostel: String
        ├── room: String
        ├── category: String                # "Maintenance" | "Academical"
        ├── title: String
        ├── description: String
        ├── status: String                  # "Open" | "In Progress" | "Resolved"
        ├── createdAt: Long                 # Used for 1-hour retraction check
        └── updatedAt: Long
```
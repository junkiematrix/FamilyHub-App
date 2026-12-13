package com.familyhub.app.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.util.Log
import androidx.core.content.ContextCompat
import com.familyhub.app.data.model.BirthdayInfo
import com.familyhub.app.data.model.ContactDetails
import java.time.LocalDate
import java.time.temporal.ChronoUnit

object ContactsHelper {
    private const val TAG = "ContactsHelper"

    /**
     * Resolves contact photo URI (if available in device contacts) for a given phone number.
     */
    fun getContactPhotoUri(context: Context, phoneNumber: String): String? {
        val cleanPhone = phoneNumber.filter { it.isDigit() || it == '+' }
        if (cleanPhone.isBlank()) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        return try {
            val lookupUri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(cleanPhone)
            )
            var photoUri: String? = null
            context.contentResolver.query(
                lookupUri,
                arrayOf(
                    ContactsContract.PhoneLookup.PHOTO_URI,
                    ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI
                ),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val pIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_URI)
                    val tIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI)
                    photoUri = if (pIdx != -1) cursor.getString(pIdx) else null
                    if (photoUri.isNullOrBlank() && tIdx != -1) {
                        photoUri = cursor.getString(tIdx)
                    }
                }
            }
            photoUri
        } catch (e: Throwable) {
            Log.e(TAG, "Error looking up contact photo", e)
            null
        }
    }

    /**
     * Extracts full contact details (name, phone, photo, birthday) from a contact URI returned by
     * the system contact picker ActivityResultContracts.PickContact().
     */
    fun resolveContactFromPicker(context: Context, contactUri: Uri): ContactDetails? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        return try {
            var contactId: Long? = null
            var displayName: String = ""
            var photoUri: String? = null
            var hasPhone = 0

            // 1. Query contact table
            context.contentResolver.query(
                contactUri,
                arrayOf(
                    ContactsContract.Contacts._ID,
                    ContactsContract.Contacts.DISPLAY_NAME,
                    ContactsContract.Contacts.PHOTO_URI,
                    ContactsContract.Contacts.HAS_PHONE_NUMBER
                ),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
                    val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
                    val photoIdx = cursor.getColumnIndex(ContactsContract.Contacts.PHOTO_URI)
                    val hasPhoneIdx = cursor.getColumnIndex(ContactsContract.Contacts.HAS_PHONE_NUMBER)

                    if (idIdx != -1) contactId = cursor.getLong(idIdx)
                    if (nameIdx != -1) displayName = cursor.getString(nameIdx) ?: ""
                    if (photoIdx != -1) photoUri = cursor.getString(photoIdx)
                    if (hasPhoneIdx != -1) hasPhone = cursor.getInt(hasPhoneIdx)
                }
            }

            if (contactId == null) return null

            // 2. Query primary phone number
            var phoneNumber = ""
            if (hasPhone > 0) {
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                    "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                    arrayOf(contactId.toString()),
                    null
                )?.use { phoneCursor ->
                    if (phoneCursor.moveToFirst()) {
                        val numIdx = phoneCursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                        if (numIdx != -1) phoneNumber = phoneCursor.getString(numIdx) ?: ""
                    }
                }
            }

            // 3. Query birthday
            val birthday = getContactBirthday(context, phoneNumber)

            ContactDetails(
                name = displayName,
                phoneNumber = phoneNumber,
                photoUri = photoUri,
                birthday = birthday
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Error resolving picked contact", e)
            null
        }
    }

    /**
     * Resolves birthday details for a given phone number by querying the device's Contacts provider.
     * Returns null if contact or birthday is not found, or if permission is not granted.
     */
    fun getContactBirthday(context: Context, phoneNumber: String): BirthdayInfo? {
        val cleanPhone = phoneNumber.filter { it.isDigit() || it == '+' }
        if (cleanPhone.isBlank()) return null

        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.d(TAG, "READ_CONTACTS permission not granted")
            return null
        }

        return try {
            // 1. Lookup contact ID & display name by phone number
            val lookupUri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(cleanPhone)
            )
            var contactId: Long? = null
            var contactName: String = ""

            context.contentResolver.query(
                lookupUri,
                arrayOf(
                    ContactsContract.PhoneLookup._ID,
                    ContactsContract.PhoneLookup.DISPLAY_NAME
                ),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idIndex = cursor.getColumnIndex(ContactsContract.PhoneLookup._ID)
                    val nameIndex = cursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                    if (idIndex != -1) contactId = cursor.getLong(idIndex)
                    if (nameIndex != -1) contactName = cursor.getString(nameIndex) ?: ""
                }
            }

            if (contactId == null) {
                Log.d(TAG, "No contact found in PhoneLookup for $cleanPhone")
                return null
            }

            // 2. Query contact events data for birthday
            val dataUri = ContactsContract.Data.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Event.START_DATE,
                ContactsContract.CommonDataKinds.Event.TYPE
            )
            val selection = "${ContactsContract.Data.CONTACT_ID} = ? AND " +
                    "${ContactsContract.Data.MIMETYPE} = ? AND " +
                    "${ContactsContract.CommonDataKinds.Event.TYPE} = ?"
            val selectionArgs = arrayOf(
                contactId.toString(),
                ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY.toString()
            )

            var rawBirthday: String? = null
            context.contentResolver.query(
                dataUri,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val dateIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.START_DATE)
                    if (dateIdx != -1) {
                        rawBirthday = cursor.getString(dateIdx)
                    }
                }
            }

            if (rawBirthday.isNullOrBlank()) {
                Log.d(TAG, "No birthday record found for contact $contactId ($contactName)")
                return null
            }

            parseBirthday(rawBirthday!!, contactName)
        } catch (e: Throwable) {
            Log.e(TAG, "Error looking up contact birthday for $phoneNumber", e)
            null
        }
    }

    /**
     * Parses standard Android Contacts birthday strings (e.g. "1998-05-14", "--05-14", "14/05/1998")
     * and calculates days remaining until next birthday and age if birth year is present.
     */
    fun parseBirthday(rawDate: String, contactName: String = "", referenceDate: LocalDate = LocalDate.now()): BirthdayInfo? {
        val trimmed = rawDate.trim()
        if (trimmed.isBlank()) return null

        try {
            var birthYear: Int? = null
            var birthMonth: Int? = null
            var birthDay: Int? = null

            when {
                // vCard standard without year: "--MM-dd" or "--MMdd"
                trimmed.startsWith("--") -> {
                    val clean = trimmed.substring(2)
                    if (clean.contains("-")) {
                        val parts = clean.split("-")
                        if (parts.size >= 2) {
                            birthMonth = parts[0].toIntOrNull()
                            birthDay = parts[1].toIntOrNull()
                        }
                    } else if (clean.length == 4) {
                        birthMonth = clean.substring(0, 2).toIntOrNull()
                        birthDay = clean.substring(2, 4).toIntOrNull()
                    }
                }
                // ISO format: "yyyy-MM-dd"
                trimmed.contains("-") -> {
                    val parts = trimmed.split("-")
                    if (parts.size == 3) {
                        birthYear = parts[0].toIntOrNull()
                        birthMonth = parts[1].toIntOrNull()
                        birthDay = parts[2].toIntOrNull()
                    }
                }
                // Slash separated: "dd/MM/yyyy" or "MM/dd/yyyy"
                trimmed.contains("/") -> {
                    val parts = trimmed.split("/")
                    if (parts.size == 3) {
                        if (parts[2].length == 4) {
                            birthYear = parts[2].toIntOrNull()
                            val first = parts[0].toIntOrNull()
                            val second = parts[1].toIntOrNull()
                            if (first != null && second != null) {
                                if (first > 12) {
                                    birthDay = first
                                    birthMonth = second
                                } else {
                                    birthMonth = first
                                    birthDay = second
                                }
                            }
                        }
                    }
                }
                // Compact: "yyyyMMdd"
                trimmed.length == 8 && trimmed.all { it.isDigit() } -> {
                    birthYear = trimmed.substring(0, 4).toIntOrNull()
                    birthMonth = trimmed.substring(4, 6).toIntOrNull()
                    birthDay = trimmed.substring(6, 8).toIntOrNull()
                }
            }

            if (birthMonth == null || birthDay == null || birthMonth !in 1..12 || birthDay !in 1..31) {
                return null
            }

            // Calculate next occurrence
            var nextBirthday = try {
                LocalDate.of(referenceDate.year, birthMonth, birthDay)
            } catch (e: Exception) {
                // Handle leap day (Feb 29) on non-leap years
                LocalDate.of(referenceDate.year, birthMonth, 28)
            }

            if (nextBirthday.isBefore(referenceDate)) {
                nextBirthday = try {
                    LocalDate.of(referenceDate.year + 1, birthMonth, birthDay)
                } catch (e: Exception) {
                    LocalDate.of(referenceDate.year + 1, birthMonth, 28)
                }
            }

            val daysRemaining = ChronoUnit.DAYS.between(referenceDate, nextBirthday).toInt()
            val nextAge = if (birthYear != null && birthYear in 1900..referenceDate.year) {
                nextBirthday.year - birthYear
            } else null

            val monthNames = arrayOf(
                "Jan", "Feb", "Mar", "Apr", "May", "Jun",
                "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
            )
            val formattedDate = "${monthNames[birthMonth - 1]} $birthDay"

            return BirthdayInfo(
                birthdayDate  = formattedDate,
                daysRemaining = daysRemaining,
                nextAge       = nextAge,
                contactName   = contactName,
                isToday       = (daysRemaining == 0)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse birthday string: $rawDate", e)
            return null
        }
    }

    /**
     * Reads all device contacts with valid phone numbers to scan for FamilyHub users.
     */
    fun getAllDeviceContacts(context: Context): List<SimpleContact> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val list = mutableListOf<SimpleContact>()
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_URI
                ),
                null, null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val photoIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_URI)

                val seenPhones = mutableSetOf<String>()
                while (cursor.moveToNext()) {
                    val name = if (nameIdx != -1) cursor.getString(nameIdx) ?: "" else ""
                    val num = if (numIdx != -1) cursor.getString(numIdx) ?: "" else ""
                    val photo = if (photoIdx != -1) cursor.getString(photoIdx) else null
                    val clean = com.familyhub.app.data.model.CloudUser.normalizePhone(num)
                    if (clean.isNotBlank() && seenPhones.add(clean)) {
                        list.add(SimpleContact(name = name, phone = num, photoUri = photo))
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching all contacts", e)
        }
        return list
    }

    /**
     * Fast single-contact lookup by phone number using PhoneLookup provider.
     * Returns the contact display name and photo URI if found in the user's contacts.
     */
    fun findContactByPhone(context: Context, phoneNumber: String): SimpleContact? {
        val clean = com.familyhub.app.data.model.CloudUser.normalizePhone(phoneNumber)
        if (clean.isBlank()) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        return try {
            val lookupUri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(clean)
            )
            var result: SimpleContact? = null
            context.contentResolver.query(
                lookupUri,
                arrayOf(
                    ContactsContract.PhoneLookup.DISPLAY_NAME,
                    ContactsContract.PhoneLookup.NUMBER,
                    ContactsContract.PhoneLookup.PHOTO_URI,
                    ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI
                ),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                    val pIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_URI)
                    val tIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI)
                    val name = if (nIdx != -1) cursor.getString(nIdx) ?: "" else ""
                    var photo = if (pIdx != -1) cursor.getString(pIdx) else null
                    if (photo.isNullOrBlank() && tIdx != -1) {
                        photo = cursor.getString(tIdx)
                    }
                    if (name.isNotBlank() || !photo.isNullOrBlank()) {
                        result = SimpleContact(name = name, phone = phoneNumber, photoUri = photo)
                    }
                }
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "Error looking up contact by phone: $phoneNumber", e)
            null
        }
    }
}

data class SimpleContact(
    val name: String,
    val phone: String,
    val photoUri: String? = null
)

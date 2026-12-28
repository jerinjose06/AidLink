package com.bitchat.android.aidlink.ui.simple

object SimpleStrings {
    // Role selection
    const val ROLE_TITLE = "How will you use AidLink?"
    const val ROLE_SUBTITLE = "Choose your role to get started. You can change this later in Settings."
    const val ROLE_CAMP_HOST_BUTTON = "I run a camp"
    const val ROLE_CAMP_HOST_DESC = "Post what your camp has and what it urgently needs."
    const val ROLE_VOLUNTEER_BUTTON = "I'm here to help"
    const val ROLE_VOLUNTEER_DESC = "See what nearby camps need and carry updates between camps."

    // Camp Setup
    const val CAMP_SETUP_DIALOG_TITLE = "Name your camp"
    const val CAMP_NAME_HINT = "Camp name (e.g. St. Mary School)"
    const val CAMP_NAME_TOO_LONG = "Name is too long. Please keep it under 24 letters."
    const val CAMP_NAME_EMPTY = "Please enter a name for your camp."
    const val CAMP_SAVE_BUTTON = "Start Camp"

    // Tabs
    const val TAB_REQUESTS = "Requests"
    const val TAB_MY_CAMP = "My Camp"
    const val TAB_CAMPS = "Camps"
    const val TAB_CHAT = "Chat"
    const val TAB_MAP = "Map"

    // Chat
    const val CHAT_SWITCH_EVERYONE = "Everyone"
    const val CHAT_SWITCH_CAMPS_ONLY = "Camps only (private)"
    const val CHAT_EVERYONE_NOTICE = "Everyone nearby can read this chat. Do not post private details. You may miss messages sent while you were away."
    const val CHAT_EVERYONE_EMPTY = "No messages yet. Say hello to nearby camps and helpers."
    const val CHAT_CAMPS_LOCKED_HELPER = "Only camps can use this chat."
    const val CHAT_CAMPS_COMING_NEXT = "Chat coming next"
    const val CHAT_INPUT_HINT = "Write a short message..."
    const val CHAT_SEND_BUTTON = "Send"
    const val CHAT_TOO_LONG = "Message is too long. Shorten it a little."
    const val CHAT_HIDE_PERSON = "Hide this person"
    const val CHAT_YOU = "You"
    const val CHAT_CAMPS_EMPTY = "No private camp messages yet."
    const val CHAT_STATUS_SHARING = "Saved. Being shared with nearby phones."
    const val CHAT_STATUS_WAITING = "Saved. Will be shared when a phone comes near."
    const val CHAT_RATE_LIMITED = "Please wait a moment"
    const val CHAT_DIFFERENT_NETWORK_NOTICE = "Some messages use a different network code and cannot be opened."

    fun chatLettersRemaining(usedBytes: Int, maxBytes: Int): String {
        val rem = maxBytes - usedBytes
        return when {
            rem < 0 -> "${-rem} bytes over limit"
            rem == 0 -> "0 letters left"
            else -> "About ${rem / 3}–$rem letters left"
        }
    }

    // Camp Network Key (Stage 2)
    const val CAMP_KEY_CREATE_BUTTON = "Create camp network"
    const val CAMP_KEY_SCAN_BUTTON = "Scan a camp's code"
    const val CAMP_KEY_SHARE_BUTTON = "Share camp code"
    const val CAMP_KEY_NEW_NETWORK_BUTTON = "Start a new camp network"
    const val CAMP_KEY_JOIN_OTHER_BUTTON = "Join another camp"
    fun campKeyNetworkCode(shortId: String) = "Network code: $shortId"
    const val CAMP_KEY_SHARE_CONFIRM_TITLE = "Show camp code?"
    const val CAMP_KEY_SHARE_WARNING = "Share this only in person, with camps you trust. Anyone who has it can read your private chat."
    const val CAMP_KEY_SHARE_CONFIRM_BUTTON = "Show code"
    const val CAMP_KEY_REPLACE_WARNING = "Camps with the old key cannot read new messages."
    const val CAMP_KEY_REPLACE_CONFIRM = "Yes, replace"
    const val CAMP_KEY_JOIN_TITLE = "Join a camp network"
    const val CAMP_KEY_JOIN_PASTE_HINT = "Paste full 'aidlink-camp:v1:...' text here..."
    const val CAMP_KEY_JOIN_CHECK_BUTTON = "Check code"
    const val CAMP_KEY_JOIN_SAVE_BUTTON = "Join this network"
    const val CAMP_KEY_CAMERA_DENIED = "Camera access is needed to scan. You can paste the camp code below instead."
    const val CAMP_KEY_CAMERA_ALLOW = "Allow camera"

    // Settings
    const val SETTINGS_TITLE = "Settings"
    const val SETTINGS_EVERYONE_NOTIF = "Notify for Everyone chat"
    const val SETTINGS_EVERYONE_NOTIF_DESC = "Show an alert when someone writes in Everyone chat."
    const val SETTINGS_BATTERY_SAVER = "Battery saver"
    const val SETTINGS_BATTERY_SAVER_DESC = "Uses less battery. Phones may take longer to notice each other."
    const val SETTINGS_LOCATION_SHARING = "Share my location"
    const val SETTINGS_LOCATION_SHARING_DESC = "Your phone's position is shared with phones running AidLink nearby. It is not sent to the internet."
    const val SETTINGS_LOCATION_SHARING_APPROX_WARNING = "Only approximate location is available. Turn on Precise location in phone settings for a more accurate map."
    const val SETTINGS_LOCATION_CLEAR = "Clear my shared location"
    const val SETTINGS_SWITCH_ROLE = "Change my role or camp name"
    const val SETTINGS_UNHIDE_ALL = "Show hidden people again"
    const val SETTINGS_CLOSE = "Done"

    // Honest Wording Status Line
    fun statusSharingActive(count: Int) = "Nearby phones: $count. Your list is being shared."
    const val STATUS_SHARING_WAITING = "No phones nearby yet. Your list is saved and will be shared when a phone comes near."

    // My Camp
    const val MY_CAMP_NEEDS_TITLE = "What we need"
    const val MY_CAMP_HAVES_TITLE = "What we have"
    const val MY_CAMP_ADD_NEED = "+ Add a need"
    const val MY_CAMP_ADD_HAVE = "+ Add what we have"
    const val MY_CAMP_EMPTY_NEEDS = "No needs listed. Tap below to ask for supplies."
    const val MY_CAMP_EMPTY_HAVES = "No items listed. Tap below to share what you have."
    const val ITEM_ACTION_MARK_FINISHED = "Mark finished"

    // Add item
    const val ADD_ITEM_TITLE_NEED = "Ask for Supplies"
    const val ADD_ITEM_TITLE_HAVE = "Share Supplies"
    const val ADD_ITEM_STEP_ITEM = "1. Pick an item"
    const val ADD_ITEM_STEP_QTY = "2. How many?"
    const val ADD_ITEM_STEP_URGENCY = "3. How urgent is it?"
    const val ADD_ITEM_SAVE_BUTTON = "Save and Share"

    // Requests
    const val REQUESTS_TITLE = "Emergency Requests"
    const val REQUESTS_EMPTY = "No requests yet. When a camp asks for help, you will see it here."
    const val CAN_HELP_BUTTON = "Can help"
    const val CAN_HELP_HOST_NOTE = "Other camps will see that you have this."
    const val CAN_HELP_HELPER_NOTE = "Please call or tell the camp directly."
    const val BADGE_NEW = "NEW"

    // Camps
    const val CAMPS_TITLE = "Nearby Camps"
    const val CAMPS_EMPTY = "No camps heard yet. As phones come near, camps will show up here."
    const val CAMPS_STALE_LABEL = "No update for a while"

    // Map
    const val MAP_WAITING_LOCATION = "Waiting for location…"
    const val MAP_NO_DEVICES = "No device positions yet. Turn on 'Share my location' in Settings."
    const val MAP_PRIVACY_NOTICE = "Positions are shared only with nearby AidLink phones."
    const val MAP_APPROX_LOCATION_WARNING = "Approximate location only. Turn on Precise location for an accurate map."
    const val MAP_LEGEND_DIRECT = "— direct link"
    const val MAP_LEGEND_MULTIHOP = "- - via another phone"
    const val MAP_LEGEND_STALE = "faded = stale (>10 min)"
    const val MAP_LEGEND_CIRCLE = "circle = GPS accuracy"
    const val MAP_NO_TILES = "Offline map not installed for this area."
    const val MAP_FIT_ALL = "Fit all"
    const val MAP_STRAIGHT_LINE_DISTANCE = "Straight-line distance"
    const val MAP_LOCATION_SHARING_OFF = "Location sharing is off. Enable it in Settings to appear on the map."
}

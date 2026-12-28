package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

public class ModuleUserProfile extends ModuleBase {
    static final String NAME_KEY = "name";
    static final String USERNAME_KEY = "username";
    static final String EMAIL_KEY = "email";
    static final String ORG_KEY = "organization";
    static final String PHONE_KEY = "phone";
    static final String PICTURE_KEY = "picture";//the one sending the url
    static final String PICTURE_PATH_KEY = "picturePath";//path to a local file
    static final String GENDER_KEY = "gender";
    static final String BYEAR_KEY = "byear";
    static final String CUSTOM_KEY = "custom";
    //the server stores a number longer than 16 characters, the minus sign included, as text and then refuses the whole update
    private static final long MAX_COMBINED_NUMBER = 999_999_999_999_999L;
    String[] namedFields = { NAME_KEY, USERNAME_KEY, EMAIL_KEY, ORG_KEY, PHONE_KEY, PICTURE_KEY, PICTURE_PATH_KEY, GENDER_KEY, BYEAR_KEY };
    boolean isSynced = true;
    UserProfile userProfileInterface;
    //fields from the old object
    String name;
    String username;
    String email;
    String org;
    String phone;
    String picture;
    String picturePath;//protected only for testing. Per-instance: was 'static', which let the last
    // instance to set a profile-picture path clobber it for every other instance.
    String gender;
    Map<String, Object> custom;
    Map<String, JSONObject> customMods;
    int byear = 0;

    ModuleUserProfile(Countly cly, CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleUserProfile] Initialising");

        userProfileInterface = new UserProfile();
    }

    /**
     * Returns &user_details= prefixed url to add to request data when making request to server
     *
     * @return a String user_details url part with provided user data
     */
    String getDataForRequest() {
        if (!isSynced) {
            isSynced = true;
            final JSONObject json = toJSON();
            if (json != null) {
                String result = json.toString();

                try {
                    result = java.net.URLEncoder.encode(result, "UTF-8");

                    if (result != null && !result.equals("")) {
                        result = "&user_details=" + result;
                        if (picturePath != null) {
                            result = result.concat("&" + PICTURE_PATH_KEY + "=" + java.net.URLEncoder.encode(picturePath, "UTF-8"));
                        }
                    } else {
                        result = "";
                        if (picturePath != null) {
                            result = "&user_details&" + PICTURE_PATH_KEY + "=" + java.net.URLEncoder.encode(picturePath, "UTF-8");
                        }
                    }
                } catch (UnsupportedEncodingException ignored) {
                    // should never happen because Android guarantees UTF-8 support
                }

                if (result != null) {
                    return result;
                }
            }
        }
        return "";
    }

    /**
     * Creates and returns a JSONObject containing the user data from this object.
     *
     * @return a JSONObject containing the user data from this object
     */
    protected JSONObject toJSON() {
        final JSONObject json = new JSONObject();

        try {
            if (name != null) {
                if ("".equals(name)) {
                    json.put(NAME_KEY, JSONObject.NULL);
                } else {
                    json.put(NAME_KEY, name);
                }
            }
            if (username != null) {
                if ("".equals(username)) {
                    json.put(USERNAME_KEY, JSONObject.NULL);
                } else {
                    json.put(USERNAME_KEY, username);
                }
            }
            if (email != null) {
                if ("".equals(email)) {
                    json.put(EMAIL_KEY, JSONObject.NULL);
                } else {
                    json.put(EMAIL_KEY, email);
                }
            }
            if (org != null) {
                if ("".equals(org)) {
                    json.put(ORG_KEY, JSONObject.NULL);
                } else {
                    json.put(ORG_KEY, org);
                }
            }
            if (phone != null) {
                if ("".equals(phone)) {
                    json.put(PHONE_KEY, JSONObject.NULL);
                } else {
                    json.put(PHONE_KEY, phone);
                }
            }
            if (picture != null) {
                if ("".equals(picture)) {
                    json.put(PICTURE_KEY, JSONObject.NULL);
                } else {
                    json.put(PICTURE_KEY, picture);
                }
            }
            if (gender != null) {
                if ("".equals(gender)) {
                    json.put(GENDER_KEY, JSONObject.NULL);
                } else {
                    json.put(GENDER_KEY, gender);
                }
            }
            if (byear != 0) {
                if (byear > 0) {
                    json.put(BYEAR_KEY, byear);
                } else {
                    json.put(BYEAR_KEY, JSONObject.NULL);
                }
            }

            JSONObject ob;
            if (custom != null) {
                UtilsInternalLimits.truncateSegmentationValues(custom, _cly.sdkInternalLimits_.maxSegmentationValues, "[ModuleUserProfile] toJSON", _cly.L);
                ob = new JSONObject(custom);
            } else {
                ob = new JSONObject();
            }
            if (customMods != null) {
                for (Map.Entry<String, JSONObject> entry : customMods.entrySet()) {
                    ob.put(entry.getKey(), entry.getValue());
                }
            }
            json.put(CUSTOM_KEY, ob);
        } catch (JSONException e) {
            L.w("[UserData] Got exception converting an UserData to JSON", e);
        }

        return json;
    }

    /**
     * Sets user data fields to values from its JSON representation.
     *
     * @param json JSON object to extract event data from
     */
    void fromJSON(final JSONObject json) {
        if (json != null) {
            name = json.optString(NAME_KEY, null);
            username = json.optString(USERNAME_KEY, null);
            email = json.optString(EMAIL_KEY, null);
            org = json.optString(ORG_KEY, null);
            phone = json.optString(PHONE_KEY, null);
            picture = json.optString(PICTURE_KEY, null);
            gender = json.optString(GENDER_KEY, null);
            byear = json.optInt(BYEAR_KEY, 0);
            if (!json.isNull(CUSTOM_KEY)) {
                JSONObject customJson;
                try {
                    customJson = json.getJSONObject(CUSTOM_KEY);
                    if (customJson.length() == 0) {
                        custom = null;
                    } else {
                        custom = new HashMap<>(customJson.length());
                        Iterator<String> nameItr = customJson.keys();
                        while (nameItr.hasNext()) {
                            final String key = nameItr.next();
                            if (!customJson.isNull(key)) {
                                custom.put(key, customJson.getString(key));
                            }
                        }
                    }
                } catch (JSONException e) {
                    L.w("[ModuleUserProfile] Got exception converting an Custom Json to Custom User data", e);
                }
            }
        }
    }

    /**
     * Atomic modifications on custom user property.
     *
     * @param key String with property name to modify
     * @param value String value to use in modification
     * @param mod String with modification command
     */
    void modifyCustomData(String key, Object value, String mod) {
        if (ignoredAfterStop("[ModuleUserProfile] modifyCustomData") || ignoredWithoutConsent("modifyCustomData")) {
            return;
        }
        try {
            if (!(value instanceof Double || value instanceof Integer || value instanceof String)) {
                L.w("[ModuleUserProfile] modifyCustomDataCommon, provided an unsupported type for 'value'");
                healthTracker.recordLogCode("w700");
                return;
            }

            // apply user property filter
            if (!UtilsListingFilters.applyUserPropertyFilter(key, configProvider)) {
                L.w("[ModuleUserProfile] modifyCustomData, key: [" + key + "] is filtered out by user property filter, omitting call");
                return;
            }

            Object valueAdded;
            String truncatedKey = UtilsInternalLimits.truncateKeyLength(key, _cly.sdkInternalLimits_.maxKeyLength, _cly.L, "[ModuleUserProfile] modifyCustomData");
            if (value instanceof String) {
                valueAdded = UtilsInternalLimits.truncateValueSize((String) value, _cly.sdkInternalLimits_.maxValueSize, _cly.L, "[ModuleUserProfile] modifyCustomData");
            } else if (UtilsInternalLimits.isSupportedDataType(value)) {
                valueAdded = value;
            } else {
                L.w("[ModuleUserProfile] modifyCustomData, provided an unsupported type for key: [" + key + "], value: [" + value + "], type: [" + value.getClass().getSimpleName() + "], mod: [" + mod + "], omitting call");
                healthTracker.recordLogCode("w700");
                return;
            }

            JSONObject pending = customMods == null ? null : customMods.get(truncatedKey);
            if (pending != null && pending.has(mod) && combineModifier(pending, mod, valueAdded)) {
                onUserPropertiesChanged(customMods);
                return;
            }
            if (pending != null || (custom != null && custom.containsKey(truncatedKey))) {
                saveBeforeDifferentChange();
            }

            if (customMods == null) {
                customMods = new HashMap<>();
            }

            JSONObject ob = new JSONObject();
            ob.put(mod, valueAdded);
            customMods.put(truncatedKey, ob);
            onUserPropertiesChanged(customMods);
        } catch (JSONException e) {
            L.e("[ModuleUserProfile] modifyCustomData, the change could not be stored, " + e);
        }
    }

    /**
     * Whether a user property call has no effect, as the app requires consent and did not get the one for "users".
     *
     * @param caller the call, for the log
     * @return true when the call has to be ignored
     */
    private boolean ignoredWithoutConsent(@NonNull String caller) {
        if (consentProvider.getConsent(Countly.CountlyFeatureNames.users)) {
            return false;
        }
        L.d("[ModuleUserProfile] " + caller + ", no consent given for users, the call is ignored");
        return true;
    }

    /**
     * Saves the pending changes before a change of the same key that can not be combined with them.
     */
    private void saveBeforeDifferentChange() {
        L.d("[ModuleUserProfile] saveBeforeDifferentChange, a pending change can not be combined with the new one, saving the pending changes first");
        saveInternal();
    }

    /**
     * Combines a modifier with the pending change of the same modifier: increments add up, multiplications multiply,
     * "$max" keeps the highest value and "$min" the lowest, "$setOnce" keeps the first value, and "$push", "$addToSet"
     * and "$pull" collect the values in call order
     *
     * @param pending the pending change of the key, changed in place
     * @param mod the modifier
     * @param value the new value
     * @return false when the values can not be combined, so the pending change is saved first
     * @throws JSONException when the combined value can not be stored
     */
    private static boolean combineModifier(@NonNull JSONObject pending, @NonNull String mod, @NonNull Object value) throws JSONException {
        switch (mod) {
            case "$push":
            case "$addToSet":
            case "$pull":
                pending.accumulate(mod, value);
                return true;
            case "$setOnce":
                return true;
            default:
                break;
        }

        Object current = pending.opt(mod);
        if (!(current instanceof Number) || !(value instanceof Number)) {
            return false;
        }
        Number combined = combineNumbers((Number) current, (Number) value, mod);
        if (combined == null) {
            return false;
        }
        pending.put(mod, combined);
        return true;
    }

    /**
     * Combines two numbers of the same modifier
     *
     * @param current the pending number
     * @param value the new number
     * @param mod "$inc", "$mul", "$max" or "$min"
     * @return the combined number, null when it can not be sent as one
     */
    @Nullable
    private static Number combineNumbers(@NonNull Number current, @NonNull Number value, @NonNull String mod) {
        double x = current.doubleValue();
        double y = value.doubleValue();
        boolean whole = !(current instanceof Double || value instanceof Double);
        switch (mod) {
            case "$inc":
                return numberToSend(x + y, whole);
            case "$mul":
                return numberToSend(x * y, whole);
            case "$max":
                return y > x ? value : current;
            case "$min":
                return y < x ? value : current;
            default:
                return null;
        }
    }

    /**
     * The form in which a combined number is sent: whole numbers stay whole, so the request carries 3 and not 3.0
     *
     * @param result the combined number
     * @param whole true when it was made of whole numbers
     * @return the number, null when it is past the number limit or not a finite number
     */
    @Nullable
    private static Number numberToSend(double result, boolean whole) {
        if (Double.isNaN(result) || Math.abs(result) > MAX_COMBINED_NUMBER) {
            return null;
        }
        if (whole) {
            return (long) result;
        }
        return result;
    }

    /**
     * This mainly performs the filtering of provided values
     * This single call would be used for both predefined properties and custom user properties
     *
     * @param data
     */
    void setPropertiesInternal(@NonNull Map<String, Object> data) {
        //a change sends the queued events first, through the request queue of the next run
        if (ignoredAfterStop("[ModuleUserProfile] setPropertiesInternal") || ignoredWithoutConsent("setPropertiesInternal")) {
            return;
        }
        if (data.isEmpty()) {
            L.w("[ModuleUserProfile] setPropertiesInternal, no data was provided");
            healthTracker.recordLogCode("w700");
            return;
        }

        //todo recheck if in the future these can be <String, Object>
        Map<String, String> dataNamedFields = new HashMap<>();
        Map<String, Object> dataCustomFields = new HashMap<>();

        for (Map.Entry<String, Object> entry : data.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();

            if (value == null) {
                L.w("[ModuleUserProfile] setPropertiesInternal, provided value for key [" + key + "] is 'null'");
                healthTracker.recordLogCode("w700");
                continue;
            }

            boolean isNamed = false;

            // limit to the picture path is applied when request is being made in the ConnectionProcessor
            if (value instanceof String) {
                if (PICTURE_PATH_KEY.equals(key) || PICTURE_KEY.equals(key)) {
                    value = UtilsInternalLimits.truncateValueSize(value.toString(), _cly.sdkInternalLimits_.maxValueSizePicture, _cly.L, "[ModuleUserProfile] setPropertiesInternal");
                } else {
                    value = UtilsInternalLimits.truncateValueSize(value.toString(), _cly.sdkInternalLimits_.maxValueSize, _cly.L, "[ModuleUserProfile] setPropertiesInternal");
                }
            }

            for (String namedField : namedFields) {
                if (namedField.equals(key)) {
                    //if it's a name field
                    isNamed = true;
                    dataNamedFields.put(key, value.toString());
                    break;
                }
            }

            if (!isNamed) {
                // user property filter
                if (!UtilsListingFilters.applyUserPropertyFilter(key, configProvider)) {
                    L.w("[ModuleUserProfile] setPropertiesInternal, key: [" + key + "] is filtered out by user property filter, omitting call");
                    continue;
                }

                String truncatedKey = UtilsInternalLimits.truncateKeyLength(key, _cly.sdkInternalLimits_.maxKeyLength, _cly.L, "[ModuleUserProfile] setPropertiesInternal");
                if (UtilsInternalLimits.isSupportedDataType(value)) {
                    Object finiteValue = UtilsInternalLimits.withoutNonFiniteNumbers(value);
                    if (!finiteValue.equals(value)) {
                        L.w("[ModuleUserProfile] setPropertiesInternal, removed NaN or infinity from the value of key: [" + key + "]");
                        healthTracker.recordLogCode("w700");
                    }
                    dataCustomFields.put(truncatedKey, finiteValue);
                } else if (UtilsInternalLimits.isNonFiniteNumber(value)) {
                    L.w("[ModuleUserProfile] setPropertiesInternal, the value of key: [" + key + "] is NaN or infinity, omitting it");
                    healthTracker.recordLogCode("w700");
                } else {
                    L.w("[ModuleUserProfile] setPropertiesInternal, provided an unsupported type for key: [" + key + "], value: [" + value + "], type: [" + value.getClass().getSimpleName() + "], omitting call");
                    healthTracker.recordLogCode("w700");
                }
            }
        }

        if (customMods != null && !Collections.disjoint(customMods.keySet(), dataCustomFields.keySet())) {
            saveBeforeDifferentChange();
        }
        if (customMods != null) {
            customMods.keySet().removeAll(dataCustomFields.keySet());
        }

        //setting predefined properties
        setData(dataNamedFields);

        //setting custom properties
        if (custom == null) {
            custom = new HashMap<>();
        }

        custom.putAll(dataCustomFields);
        onUserPropertiesChanged(custom);
    }

    private void onUserPropertiesChanged(Map<String, ?> sourceMap) {
        applyUserPropertyCacheLimit(sourceMap);
        isSynced = false;
        ModuleRequestQueue requestQueueModule = sibling(_cly.moduleRequestQueue);
        if (requestQueueModule != null && storageProvider.getEventQueueSize() > 0) {
            requestQueueModule.sendEventsIfNeeded(true);
        }
    }

    private void applyUserPropertyCacheLimit(Map<String, ?> map) {
        int cacheLimit = configProvider.getUserPropertyCacheLimit();
        while (map.size() > cacheLimit) {
            Iterator<String> iterator = map.keySet().iterator();
            if (iterator.hasNext()) {
                iterator.next();
                iterator.remove();
            }
        }
    }

    /**
     * Sets user data values.
     *
     * @param data Map with user data
     */
    public void setData(Map<String, String> data) {
        if (data.containsKey(ModuleUserProfile.NAME_KEY)) {
            name = data.get(ModuleUserProfile.NAME_KEY);
        }
        if (data.containsKey(ModuleUserProfile.USERNAME_KEY)) {
            username = data.get(ModuleUserProfile.USERNAME_KEY);
        }
        if (data.containsKey(ModuleUserProfile.EMAIL_KEY)) {
            email = data.get(ModuleUserProfile.EMAIL_KEY);
        }
        if (data.containsKey(ModuleUserProfile.ORG_KEY)) {
            org = data.get(ModuleUserProfile.ORG_KEY);
        }
        if (data.containsKey(ModuleUserProfile.PHONE_KEY)) {
            phone = data.get(ModuleUserProfile.PHONE_KEY);
        }
        if (data.containsKey(ModuleUserProfile.PICTURE_PATH_KEY)) {
            picturePath = data.get(ModuleUserProfile.PICTURE_PATH_KEY);
        }
        if (picturePath != null) {
            File sourceFile = new File(picturePath);
            if (!sourceFile.isFile()) {
                L.w("[UserData] Provided Picture path file [" + picturePath + "] can not be opened");
                healthTracker.recordLogCode("w700");
                picturePath = null;
            }
        }
        if (data.containsKey(ModuleUserProfile.PICTURE_KEY)) {
            picture = data.get(ModuleUserProfile.PICTURE_KEY);
        }
        if (data.containsKey(ModuleUserProfile.GENDER_KEY)) {
            gender = data.get(ModuleUserProfile.GENDER_KEY);
        }
        if (data.containsKey(ModuleUserProfile.BYEAR_KEY)) {
            try {
                byear = Integer.parseInt(data.get(ModuleUserProfile.BYEAR_KEY));
            } catch (NumberFormatException e) {
                L.w("[UserData] Incorrect byear number format");
                healthTracker.recordLogCode("w700");
                byear = 0;
            }
        }
    }

    void saveInternal() {
        L.d("[ModuleUserProfile] saveInternal");
        //the event flush below reaches the request queue of the next run through _cly
        if (ignoredAfterStop("[ModuleUserProfile] saveInternal")) {
            return;
        }
        String cachedUserData = getDataForRequest();
        if (cachedUserData.isEmpty()) {
            L.d("[ModuleUserProfile] saveInternal, no user data to save");
            return;
        }

        //Only the event flush is skipped when the instance is being torn down - the user data itself is
        //still sent, because this method is also what teardown calls to persist pending profile changes.
        ModuleRequestQueue requestQueueModule = sibling(_cly.moduleRequestQueue);
        if (requestQueueModule != null) {
            requestQueueModule.sendEventsIfNeeded(true);
        }

        List<String> sentProperties = sentPropertyNames();
        requestQueueProvider.sendUserData(cachedUserData);
        clearInternal();

        ModuleContent contentModule = sibling(_cly.moduleContent);
        if (contentModule != null && !sentProperties.isEmpty()) {
            contentModule.onContentTrigger(ContentTriggers.Trigger.userProperties(sentProperties));
        }
    }

    /**
     * The user properties the pending user details request sends, as content triggers name them: a user detail
     * ("email"), or "custom." and the key of a custom property
     *
     * @return the property names
     */
    @NonNull List<String> sentPropertyNames() {
        List<String> names = new ArrayList<>();
        addIfSet(names, NAME_KEY, name);
        addIfSet(names, USERNAME_KEY, username);
        addIfSet(names, EMAIL_KEY, email);
        addIfSet(names, ORG_KEY, org);
        addIfSet(names, PHONE_KEY, phone);
        addIfSet(names, PICTURE_KEY, picture != null ? picture : picturePath);
        addIfSet(names, GENDER_KEY, gender);
        if (byear != 0) {
            names.add(BYEAR_KEY);
        }

        Set<String> customKeys = new LinkedHashSet<>();
        if (custom != null) {
            customKeys.addAll(custom.keySet());
        }
        if (customMods != null) {
            customKeys.addAll(customMods.keySet());
        }
        for (String key : customKeys) {
            names.add(CUSTOM_KEY + "." + key);
        }
        return names;
    }

    /**
     * Adds a property name when the pending request sends that property
     *
     * @param names the names so far
     * @param propertyName the property name
     * @param value its pending value, null when the request does not send it
     */
    private static void addIfSet(@NonNull List<String> names, @NonNull String propertyName, @Nullable Object value) {
        if (value != null) {
            names.add(propertyName);
        }
    }

    void clearInternal() {
        L.d("[ModuleUserProfile] clearInternal");

        name = null;
        username = null;
        email = null;
        org = null;
        phone = null;
        picture = null;
        picturePath = null;
        gender = null;
        custom = null;
        customMods = null;
        byear = 0;
        isSynced = true;
    }

    /** Drops the changes that were not saved, before the "users" consent is removed. */
    @Override
    void consentWillChange(@NonNull List<String> consentThatWillChange, final boolean isConsentGiven) {
        if (!isConsentGiven && consentThatWillChange.contains(Countly.CountlyFeatureNames.users)) {
            clearInternal();
        }
    }

    @Override
    void initFinished(@NonNull final CountlyConfig config) {
        if (config.providedUserProperties != null) {
            L.i("[ModuleUserProfile] Custom user properties were provided during init [" + config.providedUserProperties.size() + "]");
            setPropertiesInternal(config.providedUserProperties);
            saveInternal();
        }
    }

    @Override
    void halt() {
        userProfileInterface = null;
    }

    public class UserProfile {
        /**
         * Increment custom property value by 1.
         *
         * @param key String with property name to increment
         */
        public void increment(String key) {
            synchronized (_cly) {
                modifyCustomData(key, 1, "$inc");
            }
        }

        /**
         * Increment custom property value by provided value.
         *
         * @param key String with property name to increment
         * @param value int value by which to increment
         */
        public void incrementBy(String key, int value) {
            synchronized (_cly) {
                modifyCustomData(key, value, "$inc");
            }
        }

        /**
         * Multiply custom property value by provided value.
         *
         * @param key String with property name to multiply
         * @param value int value by which to multiply
         */
        public void multiply(String key, int value) {
            synchronized (_cly) {
                modifyCustomData(key, value, "$mul");
            }
        }

        /**
         * Save maximal value between existing and provided.
         *
         * @param key String with property name to check for max
         * @param value int value to check for max
         */
        public void saveMax(String key, int value) {
            synchronized (_cly) {
                modifyCustomData(key, value, "$max");
            }
        }

        /**
         * Save minimal value between existing and provided.
         *
         * @param key String with property name to check for min
         * @param value int value to check for min
         */
        public void saveMin(String key, int value) {
            synchronized (_cly) {
                modifyCustomData(key, value, "$min");
            }
        }

        /**
         * Set value only if property does not exist yet
         *
         * @param key String with property name to set
         * @param value String value to set
         */
        public void setOnce(String key, String value) {
            synchronized (_cly) {
                modifyCustomData(key, value, "$setOnce");
            }
        }

        /**
         * Create array property, if property does not exist and add value to array
         * You can only use it on array properties or properties that do not exist yet
         *
         * @param key String with property name for array property
         * @param value String with value to add to array
         */
        public void push(String key, String value) {
            synchronized (_cly) {
                modifyCustomData(key, value, "$push");
            }
        }

        /**
         * Create array property, if property does not exist and add value to array, only if value is not yet in the array
         * You can only use it on array properties or properties that do not exist yet
         *
         * @param key String with property name for array property
         * @param value String with value to add to array
         */
        public void pushUnique(String key, String value) {
            synchronized (_cly) {
                modifyCustomData(key, value, "$addToSet");
            }
        }

        /**
         * Create array property, if property does not exist and remove value from array
         * You can only use it on array properties or properties that do not exist yet
         *
         * @param key String with property name for array property
         * @param value String with value to remove from array
         */
        public void pull(String key, String value) {
            synchronized (_cly) {
                modifyCustomData(key, value, "$pull");
            }
        }

        /**
         * Remove custom user property
         */
        //public void unset() {
        //    //todo add in the future
        //}

        /**
         * Set a single user property. It can be either a custom one or one of the predefined ones.
         *
         * @param key the key for the user property
         * @param value the value for the user property to be set. The value should be the allowed data type.
         */
        public void setProperty(String key, Object value) {
            synchronized (_cly) {
                L.i("[UserProfile] Calling 'setProperty'");

                Map<String, Object> data = new HashMap<>();
                data.put(key, value);

                setPropertiesInternal(data);
            }
        }

        /**
         * Provide a map of user properties to set.
         * Those can be either custom user properties or predefined user properties
         *
         * @param data
         */
        public void setProperties(Map<String, Object> data) {
            synchronized (_cly) {
                L.i("[UserProfile] Calling 'setProperties'");

                if (data == null) {
                    L.i("[UserProfile] Provided data can not be 'null'");
                    return;
                }
                setPropertiesInternal(data);
            }
        }

        /**
         * Send provided values to server
         */
        public void save() {
            synchronized (_cly) {
                L.i("[UserProfile] Calling 'save'");
                saveInternal();
            }
        }

        /**
         * Clear queued operations / modifications
         */
        public void clear() {
            synchronized (_cly) {
                L.i("[UserProfile] Calling 'clear'");
                clearInternal();
            }
        }
    }
}

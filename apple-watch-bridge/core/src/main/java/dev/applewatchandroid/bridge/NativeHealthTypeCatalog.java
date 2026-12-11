package dev.applewatchandroid.bridge;

/** Generated from Watch7,5 23S303 HealthKit; type/unit schema, not grants or support. */
final class NativeHealthTypeCatalog {
    static final String BUILD="23S303";
    static final String BUILD_21S71="21S71";
    static final String BUILD_23S620="23S620";
    static final String BUILD_16U569="16U569";
    static final long CODE_BMI=0L;
    static final long CODE_BODY_FAT=1L;
    static final long CODE_HEIGHT=2L;
    static final long CODE_BODY_MASS=3L;
    static final long CODE_LEAN_BODY_MASS=4L;
    static final long CODE_HEART_RATE=5L;
    static final long CODE_STEP_COUNT=7L;
    static final long CODE_DISTANCE_WALKING_RUNNING=8L;
    static final long CODE_BASAL_ENERGY=9L;
    static final long CODE_ACTIVE_ENERGY=10L;
    static final long CODE_FLIGHTS_CLIMBED=12L;
    static final long CODE_OXYGEN_SATURATION=14L;
    static final long CODE_BLOOD_GLUCOSE=15L;
    static final long CODE_BP_SYSTOLIC=16L;
    static final long CODE_BP_DIASTOLIC=17L;
    static final long CODE_DIETARY_ENERGY_CONSUMED=29L;
    static final long CODE_RESPIRATORY_RATE=61L;
    static final long CODE_BODY_TEMPERATURE=62L;
    static final long CODE_SLEEP_ANALYSIS=63L;
    static final long CODE_CALORIE_GOAL=67L;
    static final long CODE_APPLE_STAND_HOUR=70L;
    static final long CODE_APPLE_EXERCISE_TIME=75L;
    static final long CODE_ACTIVITY_CACHE=76L;
    static final long CODE_DIETARY_CAFFEINE=78L;
    static final long CODE_WORKOUT=79L;
    static final long CODE_DISTANCE_CYCLING=83L;
    static final long CODE_DIETARY_WATER=87L;
    static final long CODE_BASAL_BODY_TEMPERATURE=90L;
    static final long CODE_CERVICAL_MUCUS=91L;
    static final long CODE_OVULATION_TEST=92L;
    static final long CODE_MENSTRUAL_FLOW=95L;
    static final long CODE_INTERMENSTRUAL_BLEEDING=96L;
    static final long CODE_MINDFUL_SESSION=99L;
    static final long CODE_PUSH_COUNT=101L;
    static final long CODE_WORKOUT_ROUTE=102L;
    static final long CODE_STAND_HOUR_GOAL=104L;
    static final long CODE_EXERCISE_GOAL=105L;
    static final long CODE_DISTANCE_SWIMMING=110L;
    static final long CODE_SWIMMING_STROKE_COUNT=111L;
    static final long CODE_DISTANCE_WHEELCHAIR=113L;
    static final long CODE_WAIST_CIRCUMFERENCE=114L;
    static final long CODE_RESTING_HEART_RATE=118L;
    static final long CODE_VO2_MAX=124L;
    static final long CODE_WALKING_HEART_RATE_AVG=137L;
    static final long CODE_DISTANCE_DOWNHILL_SNOW_SPORTS=138L;
    static final long CODE_HRV_SDNN=139L;
    static final long CODE_HIGH_HR_EVENT=140L;
    static final long CODE_ECG=144L;
    static final long CODE_LOW_HR_EVENT=147L;
    static final long CODE_IRREGULAR_RHYTHM_EVENT=156L;
    static final long CODE_ENV_AUDIO_EXPOSURE=172L;
    static final long CODE_HEADPHONE_AUDIO_EXPOSURE=173L;
    static final long CODE_AUDIO_EXPOSURE_EVENT=178L;
    static final long CODE_APPLE_MOVE_TIME=179L;
    static final long CODE_MOVE_TIME_GOAL=180L;
    static final long CODE_WALKING_DOUBLE_SUPPORT=182L;
    static final long CODE_SIX_MINUTE_WALK=183L;
    static final long CODE_APPLE_STAND_TIME=186L;
    static final long CODE_WALKING_SPEED=187L;
    static final long CODE_WALKING_STEP_LENGTH=188L;
    static final long CODE_TOOTHBRUSHING_EVENT=189L;
    static final long CODE_WALKING_ASYMMETRY=194L;
    static final long CODE_STAIR_ASCENT_SPEED=195L;
    static final long CODE_STAIR_DESCENT_SPEED=196L;
    static final long CODE_SLEEP_DURATION_GOAL=197L;
    static final long CODE_HEADPHONE_AUDIO_EXPOSURE_EVENT=199L;
    static final long CODE_LOW_CARDIO_FITNESS_EVENT=236L;
    static final long CODE_HANDWASHING_EVENT=237L;
    static final long CODE_AFIB_BURDEN=248L;
    static final long CODE_WALKING_STEADINESS=249L;
    static final long CODE_WALKING_STEADINESS_EVENT=250L;
    static final long CODE_HYPERTENSION_EVENT=254L;
    static final long CODE_WRIST_TEMPERATURE=256L;
    static final long CODE_RUNNING_STRIDE_LENGTH=258L;
    static final long CODE_RUNNING_VERTICAL_OSCILLATION=259L;
    static final long CODE_RUNNING_GROUND_CONTACT_TIME=260L;
    static final long CODE_HR_RECOVERY_1MIN=266L;
    static final long CODE_UNDERWATER_DEPTH=269L;
    static final long CODE_RUNNING_POWER=270L;
    static final long CODE_ENV_SOUND_REDUCTION=272L;
    static final long CODE_RUNNING_SPEED=274L;
    static final long CODE_BREATHING_DISTURBANCES=275L;
    static final long CODE_SLEEP_APNEA_EVENT=276L;
    static final long CODE_WATER_TEMPERATURE=277L;
    static final long CODE_TIME_IN_DAYLIGHT=279L;
    static final long CODE_CYCLING_POWER=280L;
    static final long CODE_CYCLING_SPEED=281L;
    static final long CODE_CYCLING_CADENCE=282L;
    static final long CODE_CYCLING_FTP=283L;
    static final long CODE_PHYSICAL_EFFORT=286L;
    static final long CODE_DISTANCE_PADDLE_SPORTS=294L;
    static final long CODE_DISTANCE_ROWING=295L;
    static final long CODE_DISTANCE_CROSS_COUNTRY_SKIING=296L;
    static final long CODE_DISTANCE_SKATING_SPORTS=297L;
    static final long CODE_ESTIMATED_WORKOUT_EFFORT=298L;
    static final long CODE_ROWING_SPEED=301L;
    static final long CODE_CROSS_COUNTRY_SKIING_SPEED=302L;
    static final long CODE_PADDLE_SPORTS_SPEED=303L;
    static final long CODE_WORKOUT_EFFORT=304L;
    static final String IMAGE_SHA256="9fc7eb9ef066d2d35ef41f48f703557667bcdbc36d79be369bd0aa3674e63253";
    record Definition(int code,String identifier,String typeClass,String sampleClass,String canonicalUnit) {
        boolean quantity() { return "HKQuantityType".equals(typeClass); }
        boolean category() { return "HKCategoryType".equals(typeClass); }
        boolean workout() { return "HKWorkoutType".equals(typeClass); }
    }
    /**
     * Verified watchOS generations whose native HealthKit {@code HKSyncProtocolVersion} and
     * {@code HKDataTypeCode} slot boundaries have been audited directly from Apple binaries.
     * Unverified trains (e.g. watchOS 6–9 {@code 17*}–{@code 20*}, watchOS 27 {@code 24*})
     * are never guessed and always resolve to {@code null}.
     */
    enum WatchOsGeneration {
        /** watchOS 5.3 (iOS 12.4 era, 16U*): protocol v10, codes <= 156 (blocks watchOS 6+ >= 157). */
        WATCHOS_5_3(10, 157),
        /** watchOS 10.0–10.1.x (21R*, 21S<300): protocol v15, 294-entry table, 292/293 still reserved. */
        WATCHOS_10_EARLY(15, 294, 254, 275, 276, 285, 292, 293),
        /** watchOS 10.2–10.6.x (21S>=300, 21T*, 21U*): protocol v15, 294-entry table, 292/293 active. */
        WATCHOS_10_LATE(15, 294, 254, 275, 276, 285),
        /** watchOS 11.x (iOS 18 era, 22[RSTUV]*): protocol v16, max valid code 316, 254/285 reserved. */
        WATCHOS_11(16, 317, 254, 285),
        /** watchOS 26.x (iOS 26 era, 23[RSTUV]*): protocol v17, full 342-entry table. */
        WATCHOS_26(17, 342);

        final int protocolVersion;
        final int maxCodeExclusive;
        private final int[] reservedCodes;

        WatchOsGeneration(int protocolVersion, int maxCodeExclusive, int... reservedCodes) {
            this.protocolVersion = protocolVersion;
            this.maxCodeExclusive = maxCodeExclusive;
            this.reservedCodes = reservedCodes;
        }

        boolean supportsCode(long code) {
            if (code < 0 || code >= maxCodeExclusive) {
                return false;
            }
            for (int reserved : reservedCodes) {
                if (code == reserved) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final java.util.regex.Pattern WATCHOS_5_3_PATTERN =
            java.util.regex.Pattern.compile("16U[1-9][0-9]{2,3}[a-z]?");
    private static final java.util.regex.Pattern WATCHOS_10_R_PATTERN =
            java.util.regex.Pattern.compile("21R[1-9][0-9]{1,4}[a-z]?");
    private static final java.util.regex.Pattern WATCHOS_10_S_PATTERN =
            java.util.regex.Pattern.compile("21S([1-9][0-9]{1,4})[a-z]?");
    private static final java.util.regex.Pattern WATCHOS_10_TU_PATTERN =
            java.util.regex.Pattern.compile("21[TU][1-9][0-9]{1,4}[a-z]?");
    private static final java.util.regex.Pattern WATCHOS_11_PATTERN =
            java.util.regex.Pattern.compile("22[RSTUV][1-9][0-9]{1,4}[a-z]?");
    private static final java.util.regex.Pattern WATCHOS_26_PATTERN =
            java.util.regex.Pattern.compile("23[RSTUV][1-9][0-9]{1,4}[a-z]?");

    static final String BUILD_23U95 = "23U95";

    private NativeHealthTypeCatalog() { }

    /**
     * Resolves a verified watchOS generation strictly from an exact Apple build string
     * (no surrounding whitespace, no leading zeros, no unverified trains).
     */
    static WatchOsGeneration generationForBuild(String build) {
        if (build == null || build.length() < 5 || build.length() > 9) {
            return null;
        }
        if (WATCHOS_5_3_PATTERN.matcher(build).matches()) {
            return WatchOsGeneration.WATCHOS_5_3;
        }
        if (WATCHOS_10_R_PATTERN.matcher(build).matches()) {
            return WatchOsGeneration.WATCHOS_10_EARLY;
        }
        java.util.regex.Matcher watchOs10S = WATCHOS_10_S_PATTERN.matcher(build);
        if (watchOs10S.matches()) {
            int buildNumber = Integer.parseInt(watchOs10S.group(1));
            return buildNumber < 300
                    ? WatchOsGeneration.WATCHOS_10_EARLY
                    : WatchOsGeneration.WATCHOS_10_LATE;
        }
        if (WATCHOS_10_TU_PATTERN.matcher(build).matches()) {
            return WatchOsGeneration.WATCHOS_10_LATE;
        }
        if (WATCHOS_11_PATTERN.matcher(build).matches()) {
            return WatchOsGeneration.WATCHOS_11;
        }
        if (WATCHOS_26_PATTERN.matcher(build).matches()) {
            return WatchOsGeneration.WATCHOS_26;
        }
        return null;
    }

    static boolean isLegacyWatchOs53Build(String build) {
        return generationForBuild(build) == WatchOsGeneration.WATCHOS_5_3;
    }

    static boolean isWatchOs10Build(String build) {
        WatchOsGeneration gen = generationForBuild(build);
        return gen == WatchOsGeneration.WATCHOS_10_EARLY || gen == WatchOsGeneration.WATCHOS_10_LATE;
    }

    static boolean isWatchOs11Build(String build) {
        return generationForBuild(build) == WatchOsGeneration.WATCHOS_11;
    }

    static boolean isWatchOs26UniversalBuild(String build) {
        return generationForBuild(build) == WatchOsGeneration.WATCHOS_26;
    }

    static boolean isSupportedBuild(String build) {
        return generationForBuild(build) != null;
    }

    /** Preserve full-width code; holes/foreign builds are unknown, never narrowed or defaulted. */
    static Definition lookup(String build, Long code) {
        WatchOsGeneration gen = generationForBuild(build);
        if (gen == null || code == null || !gen.supportsCode(code) || code >= TYPES.length) {
            return null;
        }
        return TYPES[code.intValue()];
    }

    /** True for wire-verified HealthKit symptom category codes present in {@link #TYPES}. */
    static boolean isSymptomCode(long code) {
        if ((code >= 157L && code <= 171L)
                || (code >= 201L && code <= 207L)
                || (code >= 220L && code <= 226L)
                || (code >= 229L && code <= 235L)
                || (code >= 240L && code <= 242L)) {
            return code < TYPES.length && TYPES[(int) code] != null && TYPES[(int) code].category();
        }
        return false;
    }
    private static final Definition[] TYPES=new Definition[342];
    static {
        TYPES[0]=new Definition(0,"HKQuantityTypeIdentifierBodyMassIndex","HKQuantityType","HKDiscreteQuantitySample","count");
        TYPES[1]=new Definition(1,"HKQuantityTypeIdentifierBodyFatPercentage","HKQuantityType","HKDiscreteQuantitySample","%");
        TYPES[2]=new Definition(2,"HKQuantityTypeIdentifierHeight","HKQuantityType","HKDiscreteQuantitySample","m");
        TYPES[3]=new Definition(3,"HKQuantityTypeIdentifierBodyMass","HKQuantityType","HKDiscreteQuantitySample","kg");
        TYPES[4]=new Definition(4,"HKQuantityTypeIdentifierLeanBodyMass","HKQuantityType","HKDiscreteQuantitySample","kg");
        TYPES[5]=new Definition(5,"HKQuantityTypeIdentifierHeartRate","HKQuantityType","HKDiscreteQuantitySample","count/s");
        TYPES[7]=new Definition(7,"HKQuantityTypeIdentifierStepCount","HKQuantityType","HKCumulativeQuantitySample","count");
        TYPES[8]=new Definition(8,"HKQuantityTypeIdentifierDistanceWalkingRunning","HKQuantityType","HKCumulativeQuantitySample","m");
        TYPES[9]=new Definition(9,"HKQuantityTypeIdentifierBasalEnergyBurned","HKQuantityType","HKCumulativeQuantitySample","kcal");
        TYPES[10]=new Definition(10,"HKQuantityTypeIdentifierActiveEnergyBurned","HKQuantityType","HKCumulativeQuantitySample","kcal");
        TYPES[12]=new Definition(12,"HKQuantityTypeIdentifierFlightsClimbed","HKQuantityType","HKCumulativeQuantitySample","count");
        TYPES[13]=new Definition(13,"HKQuantityTypeIdentifierNikeFuel","HKQuantityType","HKCumulativeQuantitySample","count");
        TYPES[14]=new Definition(14,"HKQuantityTypeIdentifierOxygenSaturation","HKQuantityType","HKDiscreteQuantitySample","%");
        TYPES[15]=new Definition(15,"HKQuantityTypeIdentifierBloodGlucose","HKQuantityType","HKDiscreteQuantitySample","mg/dL");
        TYPES[16]=new Definition(16,"HKQuantityTypeIdentifierBloodPressureSystolic","HKQuantityType","HKDiscreteQuantitySample","mmHg");
        TYPES[17]=new Definition(17,"HKQuantityTypeIdentifierBloodPressureDiastolic","HKQuantityType","HKDiscreteQuantitySample","mmHg");
        TYPES[18]=new Definition(18,"HKQuantityTypeIdentifierBloodAlcoholContent","HKQuantityType","HKDiscreteQuantitySample","%");
        TYPES[19]=new Definition(19,"HKQuantityTypeIdentifierPeripheralPerfusionIndex","HKQuantityType","HKDiscreteQuantitySample","%");
        TYPES[20]=new Definition(20,"HKQuantityTypeIdentifierDietaryFatTotal","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[21]=new Definition(21,"HKQuantityTypeIdentifierDietaryFatPolyunsaturated","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[22]=new Definition(22,"HKQuantityTypeIdentifierDietaryFatMonounsaturated","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[23]=new Definition(23,"HKQuantityTypeIdentifierDietaryFatSaturated","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[24]=new Definition(24,"HKQuantityTypeIdentifierDietaryCholesterol","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[25]=new Definition(25,"HKQuantityTypeIdentifierDietarySodium","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[26]=new Definition(26,"HKQuantityTypeIdentifierDietaryCarbohydrates","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[27]=new Definition(27,"HKQuantityTypeIdentifierDietaryFiber","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[28]=new Definition(28,"HKQuantityTypeIdentifierDietarySugar","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[29]=new Definition(29,"HKQuantityTypeIdentifierDietaryEnergyConsumed","HKQuantityType","HKCumulativeQuantitySample","kcal");
        TYPES[30]=new Definition(30,"HKQuantityTypeIdentifierDietaryProtein","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[31]=new Definition(31,"HKQuantityTypeIdentifierDietaryVitaminA","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[32]=new Definition(32,"HKQuantityTypeIdentifierDietaryVitaminB6","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[33]=new Definition(33,"HKQuantityTypeIdentifierDietaryVitaminB12","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[34]=new Definition(34,"HKQuantityTypeIdentifierDietaryVitaminC","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[35]=new Definition(35,"HKQuantityTypeIdentifierDietaryVitaminD","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[36]=new Definition(36,"HKQuantityTypeIdentifierDietaryVitaminE","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[37]=new Definition(37,"HKQuantityTypeIdentifierDietaryVitaminK","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[38]=new Definition(38,"HKQuantityTypeIdentifierDietaryCalcium","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[39]=new Definition(39,"HKQuantityTypeIdentifierDietaryIron","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[40]=new Definition(40,"HKQuantityTypeIdentifierDietaryThiamin","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[41]=new Definition(41,"HKQuantityTypeIdentifierDietaryRiboflavin","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[42]=new Definition(42,"HKQuantityTypeIdentifierDietaryNiacin","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[43]=new Definition(43,"HKQuantityTypeIdentifierDietaryFolate","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[44]=new Definition(44,"HKQuantityTypeIdentifierDietaryBiotin","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[45]=new Definition(45,"HKQuantityTypeIdentifierDietaryPantothenicAcid","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[46]=new Definition(46,"HKQuantityTypeIdentifierDietaryPhosphorus","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[47]=new Definition(47,"HKQuantityTypeIdentifierDietaryIodine","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[48]=new Definition(48,"HKQuantityTypeIdentifierDietaryMagnesium","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[49]=new Definition(49,"HKQuantityTypeIdentifierDietaryZinc","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[50]=new Definition(50,"HKQuantityTypeIdentifierDietarySelenium","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[51]=new Definition(51,"HKQuantityTypeIdentifierDietaryCopper","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[52]=new Definition(52,"HKQuantityTypeIdentifierDietaryManganese","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[53]=new Definition(53,"HKQuantityTypeIdentifierDietaryChromium","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[54]=new Definition(54,"HKQuantityTypeIdentifierDietaryMolybdenum","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[55]=new Definition(55,"HKQuantityTypeIdentifierDietaryChloride","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[56]=new Definition(56,"HKQuantityTypeIdentifierDietaryPotassium","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[57]=new Definition(57,"HKQuantityTypeIdentifierNumberOfTimesFallen","HKQuantityType","HKCumulativeQuantitySample","count");
        TYPES[58]=new Definition(58,"HKQuantityTypeIdentifierElectrodermalActivity","HKQuantityType","HKDiscreteQuantitySample","S");
        TYPES[60]=new Definition(60,"HKQuantityTypeIdentifierInhalerUsage","HKQuantityType","HKCumulativeQuantitySample","count");
        TYPES[61]=new Definition(61,"HKQuantityTypeIdentifierRespiratoryRate","HKQuantityType","HKDiscreteQuantitySample","count/s");
        TYPES[62]=new Definition(62,"HKQuantityTypeIdentifierBodyTemperature","HKQuantityType","HKDiscreteQuantitySample","degC");
        TYPES[63]=new Definition(63,"HKCategoryTypeIdentifierSleepAnalysis","HKCategoryType","HKCategorySample",null);
        TYPES[64]=new Definition(64,"HKCharacteristicTypeIdentifierBiologicalSex","HKCharacteristicType",null,null);
        TYPES[65]=new Definition(65,"HKCharacteristicTypeIdentifierDateOfBirth","HKCharacteristicType",null,null);
        TYPES[66]=new Definition(66,"HKCharacteristicTypeIdentifierBloodType","HKCharacteristicType",null,null);
        TYPES[67]=new Definition(67,"HKDataTypeCalorieGoal","HKQuantityType","HKDiscreteQuantitySample","kcal");
        TYPES[68]=new Definition(68,"HKCategoryTypeIdentifierWatchActivation","HKCategoryType","HKCategorySample",null);
        TYPES[70]=new Definition(70,"HKCategoryTypeIdentifierAppleStandHour","HKCategoryType","HKCategorySample",null);
        TYPES[71]=new Definition(71,"HKQuantityTypeIdentifierForcedVitalCapacity","HKQuantityType","HKDiscreteQuantitySample","L");
        TYPES[72]=new Definition(72,"HKQuantityTypeIdentifierForcedExpiratoryVolume1","HKQuantityType","HKDiscreteQuantitySample","L");
        TYPES[73]=new Definition(73,"HKQuantityTypeIdentifierPeakExpiratoryFlowRate","HKQuantityType","HKDiscreteQuantitySample","L/min");
        TYPES[75]=new Definition(75,"HKQuantityTypeIdentifierAppleExerciseTime","HKQuantityType","HKCumulativeQuantitySample","min");
        TYPES[76]=new Definition(76,"HKDataTypeActivityCache","HKSampleType","HKActivityCache",null);
        TYPES[77]=new Definition(77,"HKDataTypeFitnessFriendActivitySnapshot","HKSampleType","_HKFitnessFriendActivitySnapshot",null);
        TYPES[78]=new Definition(78,"HKQuantityTypeIdentifierDietaryCaffeine","HKQuantityType","HKCumulativeQuantitySample","g");
        TYPES[79]=new Definition(79,"HKWorkoutTypeIdentifier","HKWorkoutType","HKWorkout",null);
        TYPES[80]=new Definition(80,"HKCorrelationTypeIdentifierBloodPressure","HKCorrelationType","HKCorrelation",null);
        TYPES[81]=new Definition(81,"HKCorrelationTypeIdentifierFood","HKCorrelationType","HKCorrelation",null);
        TYPES[83]=new Definition(83,"HKQuantityTypeIdentifierDistanceCycling","HKQuantityType","HKCumulativeQuantitySample","m");
        TYPES[84]=new Definition(84,"HKCharacteristicTypeIdentifierBodyMass","HKCharacteristicType",null,null);
        TYPES[85]=new Definition(85,"HKCharacteristicTypeIdentifierLeanBodyMass","HKCharacteristicType",null,null);
        TYPES[86]=new Definition(86,"HKCharacteristicTypeIdentifierHeight","HKCharacteristicType",null,null);
        TYPES[87]=new Definition(87,"HKQuantityTypeIdentifierDietaryWater","HKQuantityType","HKCumulativeQuantitySample","mL");
        TYPES[88]=new Definition(88,"HKCharacteristicTypeIdentifierFitzpatrickSkinType","HKCharacteristicType",null,null);
        TYPES[89]=new Definition(89,"HKQuantityTypeIdentifierUVExposure","HKQuantityType","HKDiscreteQuantitySample",null);
        TYPES[90]=new Definition(90,"HKQuantityTypeIdentifierBasalBodyTemperature","HKQuantityType","HKDiscreteQuantitySample","degC");
        TYPES[91]=new Definition(91,"HKCategoryTypeIdentifierCervicalMucusQuality","HKCategoryType","HKCategorySample",null);
        TYPES[92]=new Definition(92,"HKCategoryTypeIdentifierOvulationTestResult","HKCategoryType","HKCategorySample",null);
        TYPES[95]=new Definition(95,"HKCategoryTypeIdentifierMenstrualFlow","HKCategoryType","HKCategorySample",null);
        TYPES[96]=new Definition(96,"HKCategoryTypeIdentifierIntermenstrualBleeding","HKCategoryType","HKCategorySample",null);
        TYPES[97]=new Definition(97,"HKCategoryTypeIdentifierSexualActivity","HKCategoryType","HKCategorySample",null);
        TYPES[98]=new Definition(98,"HKCategoryTypeIdentifierCoachingEvent","HKCategoryType","HKCategorySample",null);
        TYPES[99]=new Definition(99,"HKCategoryTypeIdentifierMindfulSession","HKCategoryType","HKCategorySample",null);
        TYPES[100]=new Definition(100,"HKActivitySummaryTypeIdentifier","HKActivitySummaryType",null,null);
        TYPES[101]=new Definition(101,"HKQuantityTypeIdentifierPushCount","HKQuantityType","HKCumulativeQuantitySample","count");
        TYPES[102]=new Definition(102,"HKWorkoutRouteTypeIdentifier","HKSeriesType","HKWorkoutRoute",null);
        TYPES[103]=new Definition(103,"HKCharacteristicTypeIdentifierWheelchairUse","HKCharacteristicType",null,null);
        TYPES[104]=new Definition(104,"HKDataTypeAppleStandHourGoal","HKQuantityType","HKDiscreteQuantitySample","count");
        TYPES[105]=new Definition(105,"HKDataTypeBriskMinuteGoal","HKQuantityType","HKDiscreteQuantitySample","min");
        TYPES[107]=new Definition(107,"HKDocumentTypeIdentifierCDA","HKDocumentType","HKCDADocumentSample",null);
        TYPES[108]=new Definition(108,"HKDataTypeFitnessFriendAchievement","HKSampleType","_HKFitnessFriendAchievement",null);
        TYPES[109]=new Definition(109,"HKDataTypeFitnessFriendWorkout","HKSampleType","_HKFitnessFriendWorkout",null);
        TYPES[110]=new Definition(110,"HKQuantityTypeIdentifierDistanceSwimming","HKQuantityType","HKCumulativeQuantitySample","m");
        TYPES[111]=new Definition(111,"HKQuantityTypeIdentifierSwimmingStrokeCount","HKQuantityType","HKCumulativeQuantitySample","count");
        TYPES[112]=new Definition(112,"HKCategoryTypeIdentifierWheelchairUseChange","HKCategoryType","HKCategorySample",null);
        TYPES[113]=new Definition(113,"HKQuantityTypeIdentifierDistanceWheelchair","HKQuantityType","HKCumulativeQuantitySample","m");
        TYPES[114]=new Definition(114,"HKQuantityTypeIdentifierWaistCircumference","HKQuantityType","HKDiscreteQuantitySample","m");
        TYPES[116]=new Definition(116,"HKCategoryTypeIdentifierWristEvent","HKCategoryType","HKCategorySample",null);
        TYPES[118]=new Definition(118,"HKQuantityTypeIdentifierRestingHeartRate","HKQuantityType","HKDiscreteQuantitySample","count/min");
        TYPES[119]=new Definition(119,"HKDataTypeIdentifierHeartbeatSeries","HKSeriesType","HKHeartbeatSeriesSample",null);
        TYPES[124]=new Definition(124,"HKQuantityTypeIdentifierVO2Max","HKQuantityType","HKDiscreteQuantitySample","ml/(kg*min)");
        TYPES[125]=new Definition(125,"HKQuantityTypeIdentifierInsulinDelivery","HKQuantityType","HKCumulativeQuantitySample","IU");
        TYPES[126]=new Definition(126,"HKMedicalTypeIdentifierMedicationOrder","HKMedicationOrderType","HKMedicationOrder",null);
        TYPES[127]=new Definition(127,"HKMedicalTypeIdentifierMedicationDispenseRecord","HKMedicationDispenseRecordType","HKMedicationDispenseRecord",null);
        TYPES[128]=new Definition(128,"HKMedicalTypeIdentifierMedicationRecord","HKMedicationRecordType","HKMedicationRecord",null);
        TYPES[129]=new Definition(129,"HKMedicalTypeIdentifierDiagnosticTestResult","HKDiagnosticTestResultType","HKDiagnosticTestResult",null);
        TYPES[130]=new Definition(130,"HKMedicalTypeIdentifierDiagnosticTestReport","HKDiagnosticTestReportType","HKDiagnosticTestReport",null);
        TYPES[131]=new Definition(131,"HKMedicalTypeIdentifierVaccinationRecord","HKVaccinationRecordType","HKVaccinationRecord",null);
        TYPES[132]=new Definition(132,"HKMedicalTypeIdentifierConditionRecord","HKConditionRecordType","HKConditionRecord",null);
        TYPES[133]=new Definition(133,"HKMedicalTypeIdentifierAllergyRecord","HKAllergyRecordType","HKAllergyRecord",null);
        TYPES[134]=new Definition(134,"HKMedicalTypeIdentifierProcedureRecord","HKProcedureRecordType","HKProcedureRecord",null);
        TYPES[137]=new Definition(137,"HKQuantityTypeIdentifierWalkingHeartRateAverage","HKQuantityType","HKDiscreteQuantitySample","count/min");
        TYPES[138]=new Definition(138,"HKQuantityTypeIdentifierDistanceDownhillSnowSports","HKQuantityType","HKCumulativeQuantitySample","m");
        TYPES[139]=new Definition(139,"HKQuantityTypeIdentifierHeartRateVariabilitySDNN","HKQuantityType","HKDiscreteQuantitySample","ms");
        TYPES[140]=new Definition(140,"HKCategoryTypeIdentifierHighHeartRateEvent","HKCategoryType","HKCategorySample",null);
        TYPES[141]=new Definition(141,"HKCategoryTypeIdentifierHeartStudyEvent","HKCategoryType","HKCategorySample",null);
        TYPES[142]=new Definition(142,"HKMedicalTypeIdentifierAccountOwner","HKAccountOwnerType","HKAccountOwner",null);
        TYPES[143]=new Definition(143,"HKMedicalTypeIdentifierUnknownRecord","HKUnknownRecordType","HKUnknownRecord",null);
        TYPES[144]=new Definition(144,"HKDataTypeIdentifierElectrocardiogram","HKElectrocardiogramType","HKElectrocardiogram",null);
        TYPES[145]=new Definition(145,"HKDataTypeIdentifierAudiogram","HKAudiogramSampleType","HKAudiogramSample",null);
        TYPES[147]=new Definition(147,"HKCategoryTypeIdentifierLowHeartRateEvent","HKCategoryType","HKCategorySample",null);
        TYPES[149]=new Definition(149,"HKClinicalTypeIdentifierAllergyRecord","HKClinicalType","HKClinicalRecord",null);
        TYPES[150]=new Definition(150,"HKClinicalTypeIdentifierConditionRecord","HKClinicalType","HKClinicalRecord",null);
        TYPES[151]=new Definition(151,"HKClinicalTypeIdentifierImmunizationRecord","HKClinicalType","HKClinicalRecord",null);
        TYPES[152]=new Definition(152,"HKClinicalTypeIdentifierLabResultRecord","HKClinicalType","HKClinicalRecord",null);
        TYPES[153]=new Definition(153,"HKClinicalTypeIdentifierMedicationRecord","HKClinicalType","HKClinicalRecord",null);
        TYPES[154]=new Definition(154,"HKClinicalTypeIdentifierProcedureRecord","HKClinicalType","HKClinicalRecord",null);
        TYPES[155]=new Definition(155,"HKClinicalTypeIdentifierVitalSignRecord","HKClinicalType","HKClinicalRecord",null);
        TYPES[156]=new Definition(156,"HKCategoryTypeIdentifierIrregularHeartRhythmEvent","HKCategoryType","HKCategorySample",null);
        TYPES[157]=new Definition(157,"HKCategoryTypeIdentifierAbdominalCramps","HKCategoryType","HKCategorySample",null);
        TYPES[158]=new Definition(158,"HKCategoryTypeIdentifierBreastPain","HKCategoryType","HKCategorySample",null);
        TYPES[159]=new Definition(159,"HKCategoryTypeIdentifierBloating","HKCategoryType","HKCategorySample",null);
        TYPES[160]=new Definition(160,"HKCategoryTypeIdentifierHeadache","HKCategoryType","HKCategorySample",null);
        TYPES[161]=new Definition(161,"HKCategoryTypeIdentifierAcne","HKCategoryType","HKCategorySample",null);
        TYPES[162]=new Definition(162,"HKCategoryTypeIdentifierLowerBackPain","HKCategoryType","HKCategorySample",null);
        TYPES[163]=new Definition(163,"HKCategoryTypeIdentifierPelvicPain","HKCategoryType","HKCategorySample",null);
        TYPES[164]=new Definition(164,"HKCategoryTypeIdentifierMoodChanges","HKCategoryType","HKCategorySample",null);
        TYPES[165]=new Definition(165,"HKCategoryTypeIdentifierConstipation","HKCategoryType","HKCategorySample",null);
        TYPES[166]=new Definition(166,"HKCategoryTypeIdentifierDiarrhea","HKCategoryType","HKCategorySample",null);
        TYPES[167]=new Definition(167,"HKCategoryTypeIdentifierFatigue","HKCategoryType","HKCategorySample",null);
        TYPES[168]=new Definition(168,"HKCategoryTypeIdentifierNausea","HKCategoryType","HKCategorySample",null);
        TYPES[169]=new Definition(169,"HKCategoryTypeIdentifierSleepChanges","HKCategoryType","HKCategorySample",null);
        TYPES[170]=new Definition(170,"HKCategoryTypeIdentifierAppetiteChanges","HKCategoryType","HKCategorySample",null);
        TYPES[171]=new Definition(171,"HKCategoryTypeIdentifierHotFlashes","HKCategoryType","HKCategorySample",null);
        TYPES[172]=new Definition(172,"HKQuantityTypeIdentifierEnvironmentalAudioExposure","HKQuantityType","HKDiscreteQuantitySample","dBASPL");
        TYPES[173]=new Definition(173,"HKQuantityTypeIdentifierHeadphoneAudioExposure","HKQuantityType","HKDiscreteQuantitySample","dBASPL");
        TYPES[175]=new Definition(175,"HKCharacteristicTypeIdentifierUserEnteredMenstrualCycleLength","HKCharacteristicType",null,null);
        TYPES[176]=new Definition(176,"HKCharacteristicTypeIdentifierUserEnteredMenstrualPeriodLength","HKCharacteristicType",null,null);
        TYPES[177]=new Definition(177,"HKCharacteristicTypeIdentifierActivityMoveMode","HKCharacteristicType",null,null);
        TYPES[178]=new Definition(178,"HKCategoryTypeIdentifierAudioExposureEvent","HKCategoryType","HKCategorySample",null);
        TYPES[179]=new Definition(179,"HKQuantityTypeIdentifierAppleMoveTime","HKQuantityType","HKCumulativeQuantitySample","min");
        TYPES[180]=new Definition(180,"HKDataTypeAppleMoveTimeGoal","HKQuantityType","HKDiscreteQuantitySample","min");
        TYPES[182]=new Definition(182,"HKQuantityTypeIdentifierWalkingDoubleSupportPercentage","HKQuantityType","HKDiscreteQuantitySample","%");
        TYPES[183]=new Definition(183,"HKQuantityTypeIdentifierSixMinuteWalkTestDistance","HKQuantityType","HKDiscreteQuantitySample","m");
        TYPES[186]=new Definition(186,"HKQuantityTypeIdentifierAppleStandTime","HKQuantityType","HKCumulativeQuantitySample","min");
        TYPES[187]=new Definition(187,"HKQuantityTypeIdentifierWalkingSpeed","HKQuantityType","HKDiscreteQuantitySample","m/s");
        TYPES[188]=new Definition(188,"HKQuantityTypeIdentifierWalkingStepLength","HKQuantityType","HKDiscreteQuantitySample","m");
        TYPES[189]=new Definition(189,"HKCategoryTypeIdentifierToothbrushingEvent","HKCategoryType","HKCategorySample",null);
        TYPES[190]=new Definition(190,"HKCategoryTypeIdentifierActivityMoveModeChange","HKCategoryType","HKCategorySample",null);
        TYPES[191]=new Definition(191,"HKCategoryTypeIdentifierPregnancy","HKCategoryType","HKCategorySample",null);
        TYPES[192]=new Definition(192,"HKCategoryTypeIdentifierLactation","HKCategoryType","HKCategorySample",null);
        TYPES[193]=new Definition(193,"HKCategoryTypeIdentifierContraceptive","HKCategoryType","HKCategorySample",null);
        TYPES[194]=new Definition(194,"HKQuantityTypeIdentifierWalkingAsymmetryPercentage","HKQuantityType","HKDiscreteQuantitySample","%");
        TYPES[195]=new Definition(195,"HKQuantityTypeIdentifierStairAscentSpeed","HKQuantityType","HKDiscreteQuantitySample","m/s");
        TYPES[196]=new Definition(196,"HKQuantityTypeIdentifierStairDescentSpeed","HKQuantityType","HKDiscreteQuantitySample","m/s");
        TYPES[197]=new Definition(197,"HKDataTypeSleepDurationGoal","HKQuantityType","HKDiscreteQuantitySample","s");
        TYPES[198]=new Definition(198,"HKDataTypeSleepSchedule","HKSampleType","HKSleepSchedule",null);
        TYPES[199]=new Definition(199,"HKCategoryTypeIdentifierHeadphoneAudioExposureEvent","HKCategoryType","HKCategorySample",null);
        TYPES[201]=new Definition(201,"HKCategoryTypeIdentifierRapidPoundingOrFlutteringHeartbeat","HKCategoryType","HKCategorySample",null);
        TYPES[202]=new Definition(202,"HKCategoryTypeIdentifierSkippedHeartbeat","HKCategoryType","HKCategorySample",null);
        TYPES[203]=new Definition(203,"HKCategoryTypeIdentifierFever","HKCategoryType","HKCategorySample",null);
        TYPES[204]=new Definition(204,"HKCategoryTypeIdentifierShortnessOfBreath","HKCategoryType","HKCategorySample",null);
        TYPES[205]=new Definition(205,"HKCategoryTypeIdentifierChestTightnessOrPain","HKCategoryType","HKCategorySample",null);
        TYPES[206]=new Definition(206,"HKCategoryTypeIdentifierFainting","HKCategoryType","HKCategorySample",null);
        TYPES[207]=new Definition(207,"HKCategoryTypeIdentifierDizziness","HKCategoryType","HKCategorySample",null);
        TYPES[211]=new Definition(211,"HKCategoryTypeIdentifierECGOtherSymptom","HKCategoryType","HKCategorySample",null);
        TYPES[216]=new Definition(216,"HKMedicalTypeIdentifierCoverageRecord","HKCoverageRecordType","HKCoverageRecord",null);
        TYPES[217]=new Definition(217,"HKClinicalTypeIdentifierCoverageRecord","HKClinicalType","HKClinicalRecord",null);
        TYPES[218]=new Definition(218,"HKCharacteristicTypeIdentifierCardioFitnessMedicationsUse","HKCharacteristicType",null,null);
        TYPES[220]=new Definition(220,"HKCategoryTypeIdentifierVomiting","HKCategoryType","HKCategorySample",null);
        TYPES[221]=new Definition(221,"HKCategoryTypeIdentifierHeartburn","HKCategoryType","HKCategorySample",null);
        TYPES[222]=new Definition(222,"HKCategoryTypeIdentifierCoughing","HKCategoryType","HKCategorySample",null);
        TYPES[223]=new Definition(223,"HKCategoryTypeIdentifierWheezing","HKCategoryType","HKCategorySample",null);
        TYPES[224]=new Definition(224,"HKCategoryTypeIdentifierSoreThroat","HKCategoryType","HKCategorySample",null);
        TYPES[225]=new Definition(225,"HKCategoryTypeIdentifierSinusCongestion","HKCategoryType","HKCategorySample",null);
        TYPES[226]=new Definition(226,"HKCategoryTypeIdentifierRunnyNose","HKCategoryType","HKCategorySample",null);
        TYPES[229]=new Definition(229,"HKCategoryTypeIdentifierVaginalDryness","HKCategoryType","HKCategorySample",null);
        TYPES[230]=new Definition(230,"HKCategoryTypeIdentifierNightSweats","HKCategoryType","HKCategorySample",null);
        TYPES[231]=new Definition(231,"HKCategoryTypeIdentifierChills","HKCategoryType","HKCategorySample",null);
        TYPES[232]=new Definition(232,"HKCategoryTypeIdentifierHairLoss","HKCategoryType","HKCategorySample",null);
        TYPES[233]=new Definition(233,"HKCategoryTypeIdentifierDrySkin","HKCategoryType","HKCategorySample",null);
        TYPES[234]=new Definition(234,"HKCategoryTypeIdentifierBladderIncontinence","HKCategoryType","HKCategorySample",null);
        TYPES[235]=new Definition(235,"HKCategoryTypeIdentifierMemoryLapse","HKCategoryType","HKCategorySample",null);
        TYPES[236]=new Definition(236,"HKCategoryTypeIdentifierLowCardioFitnessEvent","HKCategoryType","HKCategorySample",null);
        TYPES[237]=new Definition(237,"HKCategoryTypeIdentifierHandwashingEvent","HKCategoryType","HKCategorySample",null);
        TYPES[240]=new Definition(240,"HKCategoryTypeIdentifierGeneralizedBodyAche","HKCategoryType","HKCategorySample",null);
        TYPES[241]=new Definition(241,"HKCategoryTypeIdentifierLossOfSmell","HKCategoryType","HKCategorySample",null);
        TYPES[242]=new Definition(242,"HKCategoryTypeIdentifierLossOfTaste","HKCategoryType","HKCategorySample",null);
        TYPES[243]=new Definition(243,"HKCategoryTypeIdentifierPregnancyTestResult","HKCategoryType","HKCategorySample",null);
        TYPES[244]=new Definition(244,"HKCategoryTypeIdentifierProgesteroneTestResult","HKCategoryType","HKCategorySample",null);
        TYPES[248]=new Definition(248,"HKQuantityTypeIdentifierAtrialFibrillationBurden","HKQuantityType","HKDiscreteQuantitySample","%");
        TYPES[249]=new Definition(249,"HKQuantityTypeIdentifierAppleWalkingSteadiness","HKQuantityType","HKDiscreteQuantitySample","%");
        TYPES[250]=new Definition(250,"HKCategoryTypeIdentifierAppleWalkingSteadinessEvent","HKCategoryType","HKCategorySample",null);
        TYPES[251]=new Definition(251,"HKQuantityTypeIdentifierNumberOfAlcoholicBeverages","HKQuantityType","HKCumulativeQuantitySample","count");
        TYPES[252]=new Definition(252,"HKMedicalTypeIdentifierSignedClinicalDataRecord","HKSignedClinicalDataRecordType","HKSignedClinicalDataRecord",null);
        TYPES[253]=new Definition(253,"HKVerifiableClinicalRecordTypeIdentifierVerifiableClinicalRecord","HKVerifiableClinicalRecordType","HKVerifiableClinicalRecord",null);
        TYPES[254]=new Definition(254,"HKCategoryTypeIdentifierHypertensionEvent","HKCategoryType","HKCategorySample",null);
        TYPES[256]=new Definition(256,"HKQuantityTypeIdentifierAppleSleepingWristTemperature","HKQuantityType","HKDiscreteQuantitySample","degC");
        TYPES[257]=new Definition(257,"HKVisionPrescriptionTypeIdentifier","HKPrescriptionType","HKVisionPrescription",null);
        TYPES[258]=new Definition(258,"HKQuantityTypeIdentifierRunningStrideLength","HKQuantityType","HKDiscreteQuantitySample","m");
        TYPES[259]=new Definition(259,"HKQuantityTypeIdentifierRunningVerticalOscillation","HKQuantityType","HKDiscreteQuantitySample","cm");
        TYPES[260]=new Definition(260,"HKQuantityTypeIdentifierRunningGroundContactTime","HKQuantityType","HKDiscreteQuantitySample","ms");
        TYPES[262]=new Definition(262,"HKCategoryTypeIdentifierPersistentIntermenstrualBleeding","HKCategoryType","HKCategorySample",null);
        TYPES[263]=new Definition(263,"HKCategoryTypeIdentifierProlongedMenstrualPeriods","HKCategoryType","HKCategorySample",null);
        TYPES[264]=new Definition(264,"HKCategoryTypeIdentifierIrregularMenstrualCycles","HKCategoryType","HKCategorySample",null);
        TYPES[265]=new Definition(265,"HKCategoryTypeIdentifierInfrequentMenstrualCycles","HKCategoryType","HKCategorySample",null);
        TYPES[266]=new Definition(266,"HKQuantityTypeIdentifierHeartRateRecoveryOneMinute","HKQuantityType","HKDiscreteQuantitySample","count/min");
        TYPES[267]=new Definition(267,"HKMedicalTypeIdentifierClinicalNoteRecord","HKClinicalNoteRecordType","HKClinicalNoteRecord",null);
        TYPES[268]=new Definition(268,"HKClinicalTypeIdentifierClinicalNoteRecord","HKClinicalType","HKClinicalRecord",null);
        TYPES[269]=new Definition(269,"HKQuantityTypeIdentifierUnderwaterDepth","HKQuantityType","HKDiscreteQuantitySample","m");
        TYPES[270]=new Definition(270,"HKQuantityTypeIdentifierRunningPower","HKQuantityType","HKDiscreteQuantitySample","W");
        TYPES[272]=new Definition(272,"HKQuantityTypeIdentifierEnvironmentalSoundReduction","HKQuantityType","HKDiscreteQuantitySample","dBASPL");
        TYPES[273]=new Definition(273,"HKMedicationDoseEventTypeIdentifierMedicationDoseEvent","HKMedicationDoseEventType","HKMedicationDoseEvent",null);
        TYPES[274]=new Definition(274,"HKQuantityTypeIdentifierRunningSpeed","HKQuantityType","HKDiscreteQuantitySample","m/s");
        TYPES[275]=new Definition(275,"HKQuantityTypeIdentifierAppleSleepingBreathingDisturbances","HKQuantityType","HKDiscreteQuantitySample","count");
        TYPES[276]=new Definition(276,"HKCategoryTypeIdentifierSleepApneaEvent","HKCategoryType","HKCategorySample",null);
        TYPES[277]=new Definition(277,"HKQuantityTypeIdentifierWaterTemperature","HKQuantityType","HKDiscreteQuantitySample","degC");
        TYPES[279]=new Definition(279,"HKQuantityTypeIdentifierTimeInDaylight","HKQuantityType","HKCumulativeQuantitySample","min");
        TYPES[280]=new Definition(280,"HKQuantityTypeIdentifierCyclingPower","HKQuantityType","HKDiscreteQuantitySample","W");
        TYPES[281]=new Definition(281,"HKQuantityTypeIdentifierCyclingSpeed","HKQuantityType","HKDiscreteQuantitySample","m/s");
        TYPES[282]=new Definition(282,"HKQuantityTypeIdentifierCyclingCadence","HKQuantityType","HKDiscreteQuantitySample","count/min");
        TYPES[283]=new Definition(283,"HKQuantityTypeIdentifierCyclingFunctionalThresholdPower","HKQuantityType","HKDiscreteQuantitySample","W");
        TYPES[284]=new Definition(284,"HKDataTypeStateOfMind","HKStateOfMindType","HKStateOfMind",null);
        TYPES[285]=new Definition(285,"HKQuantityTypeIdentifierHypertensivePatternMeasurement","HKQuantityType","HKDiscreteQuantitySample","count");
        TYPES[286]=new Definition(286,"HKQuantityTypeIdentifierPhysicalEffort","HKQuantityType","HKDiscreteQuantitySample","kcal/(kg*hr)");
        TYPES[287]=new Definition(287,"HKScoredAssessmentTypeIdentifierGAD7","HKScoredAssessmentType","HKGAD7Assessment",null);
        TYPES[288]=new Definition(288,"HKScoredAssessmentTypeIdentifierPHQ9","HKScoredAssessmentType","HKPHQ9Assessment",null);
        TYPES[289]=new Definition(289,"HKWorkoutZonesTypeIdentifierHeartRate","HKWorkoutZonesType","HKWorkoutZonesSample",null);
        TYPES[290]=new Definition(290,"HKWorkoutZonesTypeIdentifierCyclingPower","HKWorkoutZonesType","HKWorkoutZonesSample",null);
        TYPES[291]=new Definition(291,"HKUserTrackedConceptTypeIdentifierMedication","HKUserTrackedConceptType",null,null);
        TYPES[292]=new Definition(292,"HKDataTypeIdentifierUnprocessedBloodOxygenData","HKUnprocessedBloodOxygenDataType","HKUnprocessedBloodOxygenDataSample",null);
        TYPES[293]=new Definition(293,"HKCategoryTypeIdentifierUnsuccessfulBloodOxygenSaturationAnalysisEvent","HKCategoryType","HKCategorySample",null);
        TYPES[294]=new Definition(294,"HKQuantityTypeIdentifierDistancePaddleSports","HKQuantityType","HKCumulativeQuantitySample","m");
        TYPES[295]=new Definition(295,"HKQuantityTypeIdentifierDistanceRowing","HKQuantityType","HKCumulativeQuantitySample","m");
        TYPES[296]=new Definition(296,"HKQuantityTypeIdentifierDistanceCrossCountrySkiing","HKQuantityType","HKCumulativeQuantitySample","m");
        TYPES[297]=new Definition(297,"HKQuantityTypeIdentifierDistanceSkatingSports","HKQuantityType","HKCumulativeQuantitySample","m");
        TYPES[298]=new Definition(298,"HKQuantityTypeIdentifierEstimatedWorkoutEffortScore","HKQuantityType","HKDiscreteQuantitySample","appleEffortScore");
        TYPES[299]=new Definition(299,"HKDataTypeActivityGoalSchedule","HKSampleType","HKActivityGoalSchedule",null);
        TYPES[300]=new Definition(300,"HKDataTypePauseRingsSchedule","HKSampleType","HKPauseRingsSchedule",null);
        TYPES[301]=new Definition(301,"HKQuantityTypeIdentifierRowingSpeed","HKQuantityType","HKDiscreteQuantitySample","m/s");
        TYPES[302]=new Definition(302,"HKQuantityTypeIdentifierCrossCountrySkiingSpeed","HKQuantityType","HKDiscreteQuantitySample","m/s");
        TYPES[303]=new Definition(303,"HKQuantityTypeIdentifierPaddleSportsSpeed","HKQuantityType","HKDiscreteQuantitySample","m/s");
        TYPES[304]=new Definition(304,"HKQuantityTypeIdentifierWorkoutEffortScore","HKQuantityType","HKDiscreteQuantitySample","appleEffortScore");
        TYPES[305]=new Definition(305,"HKDataTypeAppleBalanceMetrics","HKSampleType",null,null);
        TYPES[306]=new Definition(306,"HKDataTypeUserAnnotatedMedicationConcept","HKUserAnnotatedMedicationType",null,null);
        TYPES[313]=new Definition(313,"HKCategoryTypeIdentifierBleedingDuringPregnancy","HKCategoryType","HKCategorySample",null);
        TYPES[314]=new Definition(314,"HKCategoryTypeIdentifierBleedingAfterPregnancy","HKCategoryType","HKCategorySample",null);
        TYPES[341]=new Definition(341,"HKDataTypeAppleSleepScore","HKSampleType",null,null);
    }
}

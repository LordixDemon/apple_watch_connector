#!/usr/bin/env python3
"""Build verified watchOS 26.2 rich complication visuals, slot frames, and localized face descriptions.

Produces:
  - apple-watch-companion/assets/native_faces/complication_artwork/<sha256>.webp
  - apple-watch-companion/assets/native_faces/complication_slot_frames_26_2.json
  - apple-watch-companion/assets/native_faces/builtin_complications_26_2.json
  - apple-watch-companion/assets/native_faces/face_descriptions_26_2.json
"""

from __future__ import annotations

import hashlib
import json
import plistlib
import shutil
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ASSETS_DIR = ROOT / "apple-watch-companion/assets/native_faces"
ARTWORK_DIR = ASSETS_DIR / "complication_artwork"
WATCHOS_CATALOG = ASSETS_DIR / "watchos_26_2.json"
PHOTOS_CATALOG = ASSETS_DIR / "photos_26_2.json"

WROOT = Path(
    "/Library/Developer/CoreSimulator/Volumes/watchOS_23S303/"
    "Library/Developer/CoreSimulator/Profiles/Runtimes/"
    "watchOS 26.2.simruntime/Contents/Resources/RuntimeRoot"
)
IROOT = Path(
    "/Library/Developer/CoreSimulator/Volumes/iOS_23C54/"
    "Library/Developer/CoreSimulator/Profiles/Runtimes/"
    "iOS 26.2.simruntime/Contents/Resources/RuntimeRoot"
)

LANG_MAP = {
    "en": "en",
    "en_US": "en",
    "en_GB": "en",
    "ru": "ru",
    "ru_RU": "ru",
    "zh_CN": "zh",
    "zh-Hans": "zh",
    "zh_Hans": "zh",
    "ko": "ko",
    "ko_KR": "ko",
}

SECTIONS = {
    "compass": {"en": "Compass", "ru": "Компас", "zh": "指南针", "ko": "나침반"},
    "activity": {"en": "Activity", "ru": "Активность", "zh": "健身记录", "ko": "활동"},
    "workout": {"en": "Workout", "ru": "Тренировка", "zh": "体能训练", "ko": "운동"},
    "weather": {"en": "Weather", "ru": "Погода", "zh": "天气", "ko": "날씨"},
    "calendar": {"en": "Calendar", "ru": "Календарь", "zh": "日历", "ko": "캘린더"},
    "clock": {"en": "Clock", "ru": "Часы", "zh": "时钟", "ko": "시계"},
    "battery": {"en": "Battery", "ru": "Аккумулятор", "zh": "电池", "ko": "배터리"},
    "health": {"en": "Health", "ru": "Здоровье", "zh": "健康", "ko": "건강"},
    "astronomy": {"en": "Astronomy", "ru": "Астрономия", "zh": "天文", "ko": "천문"},
    "outdoors": {"en": "Outdoors", "ru": "Природа", "zh": "户外", "ko": "아웃도어"},
    "communication": {"en": "Communication", "ru": "Связь", "zh": "通讯", "ko": "커뮤니케이션"},
    "media": {"en": "Media", "ru": "Медиа", "zh": "媒体", "ko": "미디어"},
    "findmy": {"en": "Find My", "ru": "Локатор", "zh": "查找", "ko": "나의 찾기"},
    "utilities": {"en": "Utilities", "ru": "Утилиты", "zh": "实用工具", "ko": "유틸리티"},
    "time": {"en": "Time", "ru": "Время", "zh": "时间", "ko": "시간"},
}

# Canonical curated catalog of watchOS 26.2 built-in, bundle, Ultra, and WidgetKit complications.
# Every `pickerEnabled=True` wire payload is round-trip verified on watchOS 26.2 NTKComplication.
COMPLICATION_SPECS: list[dict] = [
    # --- COMPASS (Apple Watch Ultra & Series) ---
    {
        "id": "compass.level",
        "spriteKey": "sys_compass_level",
        "section": "compass",
        "labels": {"en": "Level", "ru": "Уровень", "zh": "水平仪", "ko": "수평계"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 106],
        "wire": {
            "bundle app identifier": "com.apple.NanoCompass.watchkitapp",
            "bundle identifier": "com.apple.NanoCompass.complications.level",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoCompass.complications.level"],
            "widgetKinds": ["LevelWidget", "level", "com.apple.NanoCompass.complications.level"],
            "widgetContainers": [],
        },
    },
    {
        "id": "compass.compass",
        "spriteKey": "sys_compass_dial",
        "section": "compass",
        "labels": {"en": "Compass", "ru": "Компас", "zh": "指南针", "ko": "나침반"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 106],
        "wire": {
            "bundle app identifier": "com.apple.NanoCompass.watchkitapp",
            "bundle identifier": "com.apple.NanoCompass.complications.compass",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoCompass.complications.compass"],
            "widgetKinds": ["CompassWidget", "bearing", "compass"],
            "widgetContainers": ["com.apple.NanoCompass.watchkitapp"],
        },
    },
    {
        "id": "compass.waypoints",
        "spriteKey": "sys_compass_waypoints",
        "section": "compass",
        "labels": {"en": "Compass Waypoints", "ru": "Путевые точки", "zh": "指南针航点", "ko": "나침반 경유지"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 106],
        "wire": {
            "bundle app identifier": "com.apple.NanoCompass.watchkitapp",
            "bundle identifier": "com.apple.NanoCompass.complications.waypoints",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoCompass.complications.waypoints"],
            "widgetKinds": ["WaypointsWidget", "waypoint"],
        },
    },
    {
        "id": "compass.elevation",
        "spriteKey": "sys_compass_elevation",
        "section": "compass",
        "labels": {"en": "Elevation", "ru": "Высота", "zh": "海拔", "ko": "고도"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 106],
        "wire": {
            "bundle app identifier": "com.apple.NanoCompass.watchkitapp",
            "bundle identifier": "com.apple.NanoCompass.complications.elevation",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoCompass.complications.elevation"],
            "widgetKinds": ["ElevationWidget", "elevation", "altimeter"],
        },
    },
    # --- ACTIVITY & WORKOUT ---
    {
        "id": "activity.rings",
        "spriteKey": "com.apple.ActivityComplicationBundle",
        "section": "activity",
        "labels": {"en": "Activity", "ru": "Активность", "zh": "健身记录", "ko": "활동"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 104],
        "wire": {
            "bundle app identifier": "com.apple.ActivityMonitorApp",
            "bundle identifier": "com.apple.ActivityComplicationBundle",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.ActivityComplicationBundle", "com.apple.ActivityMonitorApp"],
            "apps": ["activity"],
            "widgetContainers": ["com.apple.ActivityMonitorApp"],
        },
    },
    {
        "id": "workout.default",
        "spriteKey": "com.apple.WorkoutComplicationBundle",
        "section": "workout",
        "labels": {"en": "Workout", "ru": "Тренировка", "zh": "体能训练", "ko": "운동"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": {
            "bundle app identifier": "com.apple.SessionTrackerApp",
            "bundle identifier": "com.apple.WorkoutComplicationBundle",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.WorkoutComplicationBundle"],
            "apps": ["workout"],
            "widgetContainers": ["com.apple.SessionTrackerApp"],
        },
    },
    # --- WEATHER ---
    {
        "id": "weather.temperature",
        "spriteKey": "com.apple.weather.weather",
        "section": "weather",
        "labels": {"en": "Temperature", "ru": "Температура", "zh": "温度", "ko": "기온"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {
            "bundle app identifier": "com.apple.weather.watchapp",
            "bundle identifier": "com.apple.weather.weather",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.weather.weather"],
            "apps": ["weather"],
            "widgetKinds": ["com.apple.weather.widget.temperature"],
            "widgetContainers": ["com.apple.weather.watchapp"],
        },
    },
    {
        "id": "weather.conditions",
        "spriteKey": "com.apple.weather.conditions",
        "section": "weather",
        "labels": {"en": "Conditions", "ru": "Погодные условия", "zh": "天气状况", "ko": "기상 상태"},
        "supportedFamilies": [6, 8, 9, 10, 11, 12],
        "wire": {
            "bundle app identifier": "com.apple.weather.watchapp",
            "bundle identifier": "com.apple.weather.conditions",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.weather.conditions"],
            "apps": ["weather conditions"],
            "widgetKinds": ["com.apple.weather.widget.conditions"],
        },
    },
    {
        "id": "weather.uv",
        "spriteKey": "com.apple.weather.ultraviolet",
        "section": "weather",
        "labels": {"en": "UV Index", "ru": "УФ‑индекс", "zh": "紫外线指数", "ko": "자외선 지수"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": {
            "bundle app identifier": "com.apple.weather.watchapp",
            "bundle identifier": "com.apple.weather.ultraviolet",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.weather.ultraviolet"],
            "widgetKinds": ["com.apple.weather.widget.uv"],
        },
    },
    {
        "id": "weather.wind",
        "spriteKey": "com.apple.weather.wind",
        "section": "weather",
        "labels": {"en": "Wind", "ru": "Ветер", "zh": "风", "ko": "바람"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": {
            "bundle app identifier": "com.apple.weather.watchapp",
            "bundle identifier": "com.apple.weather.wind",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.weather.wind"],
            "widgetKinds": ["com.apple.weather.widget.wind"],
        },
    },
    {
        "id": "weather.aqi",
        "spriteKey": "com.apple.weather.air-quality",
        "section": "weather",
        "labels": {"en": "Air Quality Index", "ru": "Качество воздуха", "zh": "空气质量指数", "ko": "대기질 지수"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {
            "bundle app identifier": "com.apple.weather.watchapp",
            "bundle identifier": "com.apple.weather.air-quality",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.weather.air-quality"],
            "widgetKinds": ["com.apple.weather.widget.airquality"],
        },
    },
    {
        "id": "weather.rain",
        "spriteKey": "com.apple.weather.precipitation.chance",
        "section": "weather",
        "labels": {"en": "Rain", "ru": "Дождь", "zh": "雨", "ko": "비"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": {
            "bundle app identifier": "com.apple.weather.watchapp",
            "bundle identifier": "com.apple.weather.precipitation.chance",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.weather.precipitation.chance"],
            "widgetKinds": ["com.apple.weather.widget.rain"],
        },
    },
    {
        "id": "weather.feelslike",
        "spriteKey": "sys_feels_like",
        "section": "weather",
        "labels": {"en": "Feels Like", "ru": "Ощущается как", "zh": "体感温度", "ko": "체감 온도"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetKinds": ["com.apple.weather.widget.feelslike"]},
    },
    {
        "id": "weather.humidity",
        "spriteKey": "sys_humidity",
        "section": "weather",
        "labels": {"en": "Humidity", "ru": "Влажность", "zh": "湿度", "ko": "습도"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetKinds": ["com.apple.weather.widget.humidity"]},
    },
    # --- CALENDAR & DATE ---
    {
        "id": "calendar.date",
        "spriteKey": "com.apple.NanoCalendarComplications.date",
        "section": "calendar",
        "labels": {"en": "Today’s Date", "ru": "Сегодняшняя дата", "zh": "今日日期", "ko": "오늘의 날짜"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 100, 106],
        "wire": {
            "bundle app identifier": "com.apple.NanoCalendar",
            "bundle identifier": "com.apple.NanoCalendarComplications.date",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoCalendarComplications.date"],
            "apps": ["date"],
            "widgetContainers": ["com.apple.DateComplicationsHost"],
        },
    },
    {
        "id": "calendar.lunar",
        "spriteKey": "com.apple.NanoCalendarComplications.date.lunarDate",
        "section": "calendar",
        "labels": {"en": "Alternate Date", "ru": "Другой календарь", "zh": "其他历法日期", "ko": "대체 날짜"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 106],
        "wire": {
            "bundle app identifier": "com.apple.NanoCalendar",
            "bundle identifier": "com.apple.NanoCalendarComplications.date.lunarDate",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoCalendarComplications.date.lunarDate"],
            "apps": ["lunar date"],
        },
    },
    {
        "id": "calendar.schedule",
        "spriteKey": "com.apple.NanoCalendarComplications.schedule",
        "section": "calendar",
        "labels": {"en": "Your Schedule", "ru": "Ваше расписание", "zh": "你的日程", "ko": "일정"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 104],
        "wire": {
            "bundle app identifier": "com.apple.NanoCalendar",
            "bundle identifier": "com.apple.NanoCalendarComplications.schedule",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoCalendarComplications.schedule"],
            "apps": ["calendar"],
            "widgetContainers": ["com.apple.NanoCalendar"],
        },
    },
    # --- BATTERY ---
    {
        "id": "battery.default",
        "spriteKey": "ntk_battery_13",
        "section": "battery",
        "labels": {"en": "Battery", "ru": "Аккумулятор", "zh": "电池", "ko": "배터리"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {"app": "battery"},
        "pickerEnabled": True,
        "matchers": {"apps": ["battery"]},
    },
    # --- CLOCK, TIMER, STOPWATCH, ALARM, WORLD CLOCK, SUNRISE ---
    {
        "id": "clock.alarm",
        "spriteKey": "ntk_alarm",
        "section": "clock",
        "labels": {"en": "Alarm", "ru": "Будильник", "zh": "闹钟", "ko": "알람"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 106],
        "wire": {"app": "alarm"},
        "pickerEnabled": True,
        "matchers": {"apps": ["alarm"], "widgetContainers": ["com.apple.NanoAlarm"]},
    },
    {
        "id": "clock.timer",
        "spriteKey": "com.apple.nanotimer.complication.default",
        "section": "clock",
        "labels": {"en": "Timer", "ru": "Таймер", "zh": "计时器", "ko": "타이머"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 106],
        "wire": {
            "bundle app identifier": "com.apple.private.NanoTimer",
            "bundle identifier": "com.apple.nanotimer.complication.default",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": [
                "com.apple.nanotimer.complication.default",
                "com.apple.nanotimer.complication.recents",
            ],
            "apps": ["timer"],
            "widgetContainers": ["com.apple.private.NanoTimer"],
            "widgetKinds": ["TimerWidget"],
        },
    },
    {
        "id": "clock.stopwatch",
        "spriteKey": "ntk_stopwatch_4",
        "section": "clock",
        "labels": {"en": "Stopwatch", "ru": "Секундомер", "zh": "秒表", "ko": "스톱워치"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 106],
        "wire": {"app": "stopwatch"},
        "pickerEnabled": True,
        "matchers": {"apps": ["stopwatch"], "widgetContainers": ["com.apple.NanoStopwatch"]},
    },
    {
        "id": "clock.sunrise",
        "spriteKey": "com.apple.NanoWorldClock.sunrise",
        "section": "clock",
        "labels": {"en": "Sunrise / Sunset", "ru": "Восход/заход", "zh": "日出/日落", "ko": "일출/일몰"},
        "supportedFamilies": [3, 6, 8, 10, 11, 12, 104],
        "wire": {
            "bundle app identifier": "com.apple.NanoWorldClock",
            "bundle identifier": "com.apple.NanoWorldClock.sunrise",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoWorldClock.sunrise"],
            "apps": ["sunrise"],
            "widgetKinds": ["sunrise", "SunriseSunset"],
        },
    },
    {
        "id": "clock.world_clock",
        "spriteKey": "ntk_world_clock_5",
        "section": "clock",
        "labels": {"en": "World Clock", "ru": "Мировые часы", "zh": "世界时钟", "ko": "세계 시계"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,  # Requires user city ID; matched visually when Watch configures a city.
        "pickerEnabled": False,
        "matchers": {
            "apps": ["world clock"],
            "bundleIds": ["com.apple.NanoTimeKit.DigitalWorldClock"],
            "widgetContainers": ["com.apple.NanoWorldClock"],
        },
    },
    # --- TIME SUBDIALS ---
    {
        "id": "time.digital",
        "spriteKey": "com.apple.NanoTimeKit.DigitalTime",
        "section": "time",
        "labels": {"en": "Digital Time", "ru": "Цифровое время", "zh": "数字时间", "ko": "디지털 시간"},
        "supportedFamilies": [9, 10, 106],
        "wire": {"app": "digital time"},
        "pickerEnabled": True,
        "matchers": {
            "apps": ["digital time", "digital time no seconds"],
            "bundleIds": ["com.apple.NanoTimeKit.DigitalTime"],
        },
    },
    {
        "id": "time.digital_seconds",
        "spriteKey": "com.apple.NanoTimeKit.DigitalSeconds",
        "section": "time",
        "labels": {"en": "Digital Seconds", "ru": "Цифровые секунды", "zh": "数字秒数", "ko": "디지털 초"},
        "supportedFamilies": [10, 12],
        "wire": {"bundle app identifier": "", "bundle identifier": "com.apple.NanoTimeKit.DigitalSeconds"},
        "pickerEnabled": True,
        "matchers": {"bundleIds": ["com.apple.NanoTimeKit.DigitalSeconds"]},
    },
    {
        "id": "time.analog",
        "spriteKey": "com.apple.NanoTimeKit.AnalogTime",
        "section": "time",
        "labels": {"en": "Analog Time", "ru": "Аналоговое время", "zh": "指针时间", "ko": "아날로그 시간"},
        "supportedFamilies": [10, 12],
        "wire": {"bundle app identifier": "", "bundle identifier": "com.apple.NanoTimeKit.AnalogTime"},
        "pickerEnabled": True,
        "matchers": {"bundleIds": ["com.apple.NanoTimeKit.AnalogTime"]},
    },
    {
        "id": "time.analog_seconds",
        "spriteKey": "com.apple.NanoTimeKit.AnalogSeconds",
        "section": "time",
        "labels": {"en": "Analog Seconds", "ru": "Аналоговые секунды", "zh": "指针秒针", "ko": "아날로그 초"},
        "supportedFamilies": [10, 12],
        "wire": {"bundle app identifier": "", "bundle identifier": "com.apple.NanoTimeKit.AnalogSeconds"},
        "pickerEnabled": True,
        "matchers": {"bundleIds": ["com.apple.NanoTimeKit.AnalogSeconds"]},
    },
    {
        "id": "time.monogram",
        "spriteKey": None,  # Dynamically rendered from watch.monogramSync.text!
        "section": "time",
        "labels": {"en": "Monogram", "ru": "Монограмма", "zh": "字母组合", "ko": "모노그램"},
        "supportedFamilies": [9, 10, 101, 106],
        "wire": {"app": "monogram"},
        "pickerEnabled": True,
        "matchers": {"apps": ["monogram"]},
    },
    # --- HEALTH & WELLNESS ---
    {
        "id": "health.heart_rate",
        "spriteKey": "ntk_heartrate",
        "section": "health",
        "labels": {"en": "Heart Rate", "ru": "Пульс", "zh": "心率", "ko": "심박수"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": {"app": "heartrate"},
        "pickerEnabled": True,
        "matchers": {"apps": ["heartrate"], "widgetContainers": ["com.apple.HeartRate"]},
    },
    {
        "id": "health.sleep",
        "spriteKey": "com.apple.NanoSleep.watchkitapp",
        "section": "health",
        "labels": {"en": "Sleep", "ru": "Сон", "zh": "睡眠", "ko": "수면"},
        "supportedFamilies": [8, 9, 10, 12],
        "wire": {
            "bundle app identifier": "com.apple.NanoSleep.watchkitapp",
            "bundle identifier": "com.apple.NanoSleep.watchkitapp",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoSleep.watchkitapp", "com.apple.NanoSleepComplication"],
            "widgetContainers": ["com.apple.NanoSleep.watchkitapp"],
        },
    },
    {
        "id": "health.mindfulness",
        "spriteKey": "com.apple.Mind",
        "section": "health",
        "labels": {"en": "Mindfulness", "ru": "Осознанность", "zh": "正念", "ko": "마음 챙기기"},
        "supportedFamilies": [8, 9, 10, 12],
        "wire": {"bundle app identifier": "com.apple.Mind", "bundle identifier": "com.apple.Mind"},
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.Mind", "com.apple.MindComplicationBundle"],
            "apps": ["breathing"],
            "widgetContainers": ["com.apple.Mind"],
        },
    },
    {
        "id": "health.cycle_tracking",
        "spriteKey": "com.apple.NanoMenstrualCyclesComplication",
        "section": "health",
        "labels": {"en": "Cycle Tracking", "ru": "Дневник цикла", "zh": "经期跟踪", "ko": "생리 주기 추적"},
        "supportedFamilies": [8, 9, 10, 12],
        "wire": {
            "bundle app identifier": "com.apple.NanoMenstrualCycles",
            "bundle identifier": "com.apple.NanoMenstrualCyclesComplication",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoMenstrualCyclesComplication"],
            "widgetContainers": ["com.apple.NanoMenstrualCycles"],
        },
    },
    {
        "id": "health.noise",
        "spriteKey": "com.apple.NoiseComplications",
        "section": "health",
        "labels": {"en": "Noise", "ru": "Шум", "zh": "噪声", "ko": "소음"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": {
            "bundle app identifier": "com.apple.Noise",
            "bundle identifier": "com.apple.NoiseComplications",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NoiseComplications"],
            "widgetContainers": ["com.apple.Noise"],
        },
    },
    {
        "id": "health.vitals",
        "spriteKey": "sys_vitals",
        "section": "health",
        "labels": {"en": "Vitals", "ru": "Жизненные показатели", "zh": "生命体征", "ko": "활력 징후"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.NanoHealthBalance"]},
    },
    {
        "id": "health.medications",
        "spriteKey": "sys_medications",
        "section": "health",
        "labels": {"en": "Medications", "ru": "Лекарства", "zh": "用药", "ko": "약"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.NanoMedications"]},
    },
    {
        "id": "health.blood_oxygen",
        "spriteKey": "sys_blood_oxygen",
        "section": "health",
        "labels": {"en": "Blood Oxygen", "ru": "Кислород в крови", "zh": "血氧", "ko": "혈중 산소"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.NanoOxygenSaturation"]},
    },
    # --- ASTRONOMY & OUTDOORS ---
    {
        "id": "astronomy.solar",
        "spriteKey": "ntk_solar_38",
        "section": "astronomy",
        "labels": {"en": "Solar", "ru": "Солнечный", "zh": "太阳", "ko": "태양"},
        "supportedFamilies": [8, 9, 10, 12],
        "wire": {"app": "solar"},
        "pickerEnabled": True,
        "matchers": {"apps": ["solar"]},
    },
    {
        "id": "astronomy.moon_phase",
        "spriteKey": "com.apple.astronomy.NTKMoonPhaseComplication",
        "section": "astronomy",
        "labels": {"en": "Moon Phase", "ru": "Фаза Луны", "zh": "月相", "ko": "달의 위상"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {"bundle app identifier": "", "bundle identifier": "com.apple.astronomy.NTKMoonPhaseComplication"},
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.astronomy.NTKMoonPhaseComplication"],
            "apps": ["moon phase"],
        },
    },
    {
        "id": "astronomy.earth",
        "spriteKey": "com.apple.astronomy.complication.0d",
        "section": "astronomy",
        "labels": {"en": "Earth", "ru": "Земля", "zh": "地球", "ko": "지구"},
        "supportedFamilies": [8, 9, 10, 11, 12],
        "wire": {"bundle app identifier": "", "bundle identifier": "com.apple.astronomy.complication.0d"},
        "pickerEnabled": True,
        "matchers": {"bundleIds": ["com.apple.astronomy.complication.0d"]},
    },
    {
        "id": "astronomy.moon",
        "spriteKey": "com.apple.astronomy.complication.1d",
        "section": "astronomy",
        "labels": {"en": "Moon", "ru": "Луна", "zh": "月球", "ko": "달"},
        "supportedFamilies": [8, 9, 10, 11, 12],
        "wire": {"bundle app identifier": "", "bundle identifier": "com.apple.astronomy.complication.1d"},
        "pickerEnabled": True,
        "matchers": {"bundleIds": ["com.apple.astronomy.complication.1d"]},
    },
    {
        "id": "astronomy.orrery",
        "spriteKey": "com.apple.astronomy.complication.2d",
        "section": "astronomy",
        "labels": {"en": "Solar System", "ru": "Солнечная система", "zh": "太阳系", "ko": "태양계"},
        "supportedFamilies": [8, 9, 10, 11, 12],
        "wire": {"bundle app identifier": "", "bundle identifier": "com.apple.astronomy.complication.2d"},
        "pickerEnabled": True,
        "matchers": {"bundleIds": ["com.apple.astronomy.complication.2d"]},
    },
    {
        "id": "outdoors.depth",
        "spriteKey": "sys_depth",
        "section": "outdoors",
        "labels": {"en": "Depth", "ru": "Глубина", "zh": "水深", "ko": "수심"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.Depth"], "bundleIds": ["com.apple.DepthComplication"]},
    },
    {
        "id": "outdoors.tides",
        "spriteKey": "sys_tides",
        "section": "outdoors",
        "labels": {"en": "Tides", "ru": "Приливы", "zh": "潮汐", "ko": "조수"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.Urchin"]},
    },
    # --- COMMUNICATION ---
    {
        "id": "comm.messages",
        "spriteKey": "com.apple.MessagesComplication",
        "section": "communication",
        "labels": {"en": "Messages", "ru": "Сообщения", "zh": "信息", "ko": "메시지"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {
            "bundle app identifier": "com.apple.MobileSMS",
            "bundle identifier": "com.apple.MessagesComplication",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.MessagesComplication"],
            "apps": ["messages"],
            "widgetContainers": ["com.apple.MobileSMS"],
        },
    },
    {
        "id": "comm.phone",
        "spriteKey": "ntk_phone",
        "section": "communication",
        "labels": {"en": "Phone", "ru": "Телефон", "zh": "电话", "ko": "전화"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {"app": "phone"},
        "pickerEnabled": True,
        "matchers": {"apps": ["phone"], "widgetContainers": ["com.apple.NanoPhone"]},
    },
    {
        "id": "comm.mail",
        "spriteKey": "ntk_mail",
        "section": "communication",
        "labels": {"en": "Mail", "ru": "Почта", "zh": "邮件", "ko": "Mail"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {"app": "mail"},
        "pickerEnabled": True,
        "matchers": {"apps": ["mail"], "widgetContainers": ["com.apple.NanoMail"]},
    },
    {
        "id": "comm.walkie_talkie",
        "spriteKey": "ntk_walkie_talkie",
        "section": "communication",
        "labels": {"en": "Walkie-Talkie", "ru": "Рация", "zh": "对讲机", "ko": "워키토키"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {"app": "walkie-talkie"},
        "pickerEnabled": True,
        "matchers": {"apps": ["walkie-talkie"], "widgetContainers": ["com.apple.tincan"]},
    },
    # --- MEDIA ---
    {
        "id": "media.music",
        "spriteKey": "ntk_music_17",
        "section": "media",
        "labels": {"en": "Music", "ru": "Музыка", "zh": "音乐", "ko": "음악"},
        "supportedFamilies": [8, 9, 10, 12],
        "wire": {"app": "music"},
        "pickerEnabled": True,
        "matchers": {"apps": ["music"], "widgetContainers": ["com.apple.NanoMusic"]},
    },
    {
        "id": "media.now_playing",
        "spriteKey": "ntk_now_playing_34",
        "section": "media",
        "labels": {"en": "Now Playing", "ru": "Исполняется", "zh": "播放中", "ko": "지금 재생 중"},
        "supportedFamilies": [3],
        "wire": {"app": "now playing"},
        "pickerEnabled": True,
        "matchers": {"apps": ["now playing"], "widgetContainers": ["com.apple.NanoNowPlaying"]},
    },
    {
        "id": "media.podcasts",
        "spriteKey": "ntk_podcast_42",
        "section": "media",
        "labels": {"en": "Podcasts", "ru": "Подкасты", "zh": "播客", "ko": "팟캐스트"},
        "supportedFamilies": [8, 9, 10, 12],
        "wire": {"app": "podcast"},
        "pickerEnabled": True,
        "matchers": {"apps": ["podcast"], "widgetContainers": ["com.apple.podcasts"]},
    },
    {
        "id": "media.radio",
        "spriteKey": "ntk_radio_35",
        "section": "media",
        "labels": {"en": "Radio", "ru": "Радио", "zh": "广播", "ko": "라디오"},
        "supportedFamilies": [3, 8, 9, 10, 11, 12],
        "wire": {"app": "radio"},
        "pickerEnabled": True,
        "matchers": {"apps": ["radio"]},
    },
    {
        "id": "media.audiobooks",
        "spriteKey": "com.apple.NanoBooksComplications",
        "section": "media",
        "labels": {"en": "Audiobooks", "ru": "Аудиокниги", "zh": "有声书", "ko": "오디오북"},
        "supportedFamilies": [3, 8, 9, 10, 11, 12],
        "wire": {
            "bundle app identifier": "com.apple.NanoBooks",
            "bundle identifier": "com.apple.NanoBooksComplications",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoBooksComplications"],
            "widgetContainers": ["com.apple.NanoBooks"],
        },
    },
    {
        "id": "media.voice_memos",
        "spriteKey": "com.apple.VoiceMemos",
        "section": "media",
        "labels": {"en": "Voice Memos", "ru": "Диктофон", "zh": "语音备忘录", "ko": "음성 메모"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.VoiceMemos"]},
    },
    # --- FIND MY ---
    {
        "id": "findmy.devices",
        "spriteKey": "sys_find_devices",
        "section": "findmy",
        "labels": {"en": "Find Devices", "ru": "Найти устройства", "zh": "查找设备", "ko": "기기 찾기"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {
            "widgetContainers": ["com.apple.findmy.finddevices"],
            "widgetKinds": ["com.apple.findmy.finddevices.widget"],
        },
    },
    {
        "id": "findmy.items",
        "spriteKey": "sys_find_items",
        "section": "findmy",
        "labels": {"en": "Find Items", "ru": "Найти вещи", "zh": "查找物品", "ko": "물품 찾기"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {
            "widgetContainers": ["com.apple.findmy.finditems"],
            "widgetKinds": ["com.apple.findmy.finditems.widget"],
        },
    },
    {
        "id": "findmy.people",
        "spriteKey": "sys_find_people",
        "section": "findmy",
        "labels": {"en": "Find People", "ru": "Найти людей", "zh": "查找联系人", "ko": "사람 찾기"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": {"app": "find my"},
        "pickerEnabled": True,
        "matchers": {
            "apps": ["find my"],
            "widgetContainers": ["com.apple.findmy.findpeople"],
            "widgetKinds": ["com.apple.findmy.findpeople.widget"],
        },
    },
    # --- UTILITIES & APPS ---
    {
        "id": "util.reminders",
        "spriteKey": "com.apple.NanoReminders.ComplicationBundle",
        "section": "utilities",
        "labels": {"en": "Reminders", "ru": "Напоминания", "zh": "提醒事项", "ko": "미리 알림"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12, 104],
        "wire": {
            "bundle app identifier": "com.apple.NanoReminders",
            "bundle identifier": "com.apple.NanoReminders.ComplicationBundle",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoReminders.ComplicationBundle"],
            "apps": ["reminders"],
            "widgetContainers": ["com.apple.NanoReminders"],
        },
    },
    {
        "id": "util.cellular",
        "spriteKey": "com.apple.NanoTimeKit.NTKCellularConnectivityComplicationDataSource",
        "section": "utilities",
        "labels": {"en": "Cellular", "ru": "Сотовая связь", "zh": "蜂窝网络", "ko": "셀룰러"},
        "supportedFamilies": [8, 9, 10, 12],
        "wire": {
            "bundle app identifier": "",
            "bundle identifier": "com.apple.NanoTimeKit.NTKCellularConnectivityComplicationDataSource",
        },
        "pickerEnabled": True,
        "matchers": {
            "bundleIds": ["com.apple.NanoTimeKit.NTKCellularConnectivityComplicationDataSource"],
            "apps": ["connectivity"],
        },
    },
    {
        "id": "util.maps",
        "spriteKey": "ntk_maps",
        "section": "utilities",
        "labels": {"en": "Maps", "ru": "Карты", "zh": "地图", "ko": "지도"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {"app": "maps"},
        "pickerEnabled": True,
        "matchers": {
            "apps": ["maps"],
            "bundleIds": ["com.apple.NanoMaps.NanoMapsComplications"],
            "widgetContainers": ["com.apple.NanoMaps"],
        },
    },
    {
        "id": "util.home",
        "spriteKey": "ntk_homekit",
        "section": "utilities",
        "labels": {"en": "Home", "ru": "Дом", "zh": "家庭", "ko": "홈"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {"app": "homekit"},
        "pickerEnabled": True,
        "matchers": {"apps": ["homekit"], "widgetContainers": ["com.apple.NanoHome"]},
    },
    {
        "id": "util.remote",
        "spriteKey": "ntk_remote",
        "section": "utilities",
        "labels": {"en": "Remote", "ru": "Пульт", "zh": "遥控器", "ko": "리모컨"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {"app": "remote"},
        "pickerEnabled": True,
        "matchers": {"apps": ["remote"], "widgetContainers": ["com.apple.NanoRemote"]},
    },
    {
        "id": "util.siri",
        "spriteKey": "ntk_siri",
        "section": "utilities",
        "labels": {"en": "Siri", "ru": "Siri", "zh": "Siri", "ko": "Siri"},
        "supportedFamilies": [3, 6, 8, 9, 10, 12],
        "wire": {"app": "siri"},
        "pickerEnabled": True,
        "matchers": {"apps": ["siri"]},
    },
    {
        "id": "util.news",
        "spriteKey": "ntk_news",
        "section": "utilities",
        "labels": {"en": "News", "ru": "Новости", "zh": "新闻", "ko": "뉴스"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": {"app": "news"},
        "pickerEnabled": True,
        "matchers": {"apps": ["news"], "widgetContainers": ["com.apple.nanonews"]},
    },
    {
        "id": "util.camera",
        "spriteKey": "sys_camera",
        "section": "utilities",
        "labels": {"en": "Camera Remote", "ru": "Пульт Камеры", "zh": "相机遥控器", "ko": "카메라 리모컨"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.NanoCamera"]},
    },
    {
        "id": "util.calculator",
        "spriteKey": "sys_calculator",
        "section": "utilities",
        "labels": {"en": "Calculator", "ru": "Калькулятор", "zh": "计算器", "ko": "계산기"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.NanoCalculator.watchkitapp"]},
    },
    {
        "id": "util.translate",
        "spriteKey": "sys_translate",
        "section": "utilities",
        "labels": {"en": "Translate", "ru": "Перевод", "zh": "翻译", "ko": "번역"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.NanoTranslate"]},
    },
    {
        "id": "util.stocks",
        "spriteKey": "sys_stocks",
        "section": "utilities",
        "labels": {"en": "Stocks", "ru": "Акции", "zh": "股市", "ko": "주식"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.stocks.watchapp"]},
    },
    {
        "id": "util.shortcuts",
        "spriteKey": "sys_shortcuts",
        "section": "utilities",
        "labels": {"en": "Shortcuts", "ru": "Команды", "zh": "快捷指令", "ko": "단축어"},
        "supportedFamilies": [3, 6, 8, 9, 10, 11, 12],
        "wire": None,
        "pickerEnabled": False,
        "matchers": {"widgetContainers": ["com.apple.shortcuts.watch"]},
    },
]


def load_strings_dir(bundle_dir: Path) -> dict[str, dict[str, str]]:
    res: dict[str, dict[str, str]] = {}
    if not bundle_dir.exists():
        return res
    for lt in sorted(bundle_dir.rglob("*.loctable")):
        try:
            d = plistlib.loads(lt.read_bytes())
        except Exception:
            continue
        if not isinstance(d, dict):
            continue
        for lkey, ldict in d.items():
            lang = LANG_MAP.get(lkey)
            if not lang or not isinstance(ldict, dict):
                continue
            for k, v in ldict.items():
                if isinstance(k, str) and isinstance(v, str) and v.strip():
                    res.setdefault(k, {}).setdefault(lang, v)
    for lproj in sorted(bundle_dir.glob("*.lproj")):
        lang = LANG_MAP.get(lproj.stem)
        if not lang:
            continue
        for st in sorted(lproj.glob("*.strings")):
            try:
                d = plistlib.loads(st.read_bytes())
            except Exception:
                continue
            if not isinstance(d, dict):
                continue
            for k, v in d.items():
                if isinstance(k, str) and isinstance(v, str) and v.strip():
                    res.setdefault(k, {}).setdefault(lang, v)
    return res


def build_face_descriptions(en_probed_path: Path) -> dict:
    wcat = json.loads(WATCHOS_CATALOG.read_text())
    pcat = json.loads(PHOTOS_CATALOG.read_text())
    all_fams = [t["family"] for t in wcat["templates"]] + [t["family"] for t in pcat["templates"]]

    ntk_strings: dict[str, dict[str, str]] = {}
    for base in [
        IROOT / "System/Library/PrivateFrameworks/NanoTimeKit.framework",
        WROOT / "System/Library/PrivateFrameworks/NanoTimeKit.framework",
    ]:
        for k, langs in load_strings_dir(base).items():
            dest = ntk_strings.setdefault(k, {})
            for l, v in langs.items():
                dest.setdefault(l, v)

    bundle_strings: dict[str, dict[str, dict[str, str]]] = {}
    for base in [
        IROOT / "System/Library/NanoTimeKit/FaceBundles",
        WROOT / "System/Library/NanoTimeKit/FaceBundles",
    ]:
        if not base.exists():
            continue
        for b in sorted(base.glob("*.bundle")):
            ip = b / "Info.plist"
            bid = None
            if ip.exists():
                try:
                    bid = plistlib.loads(ip.read_bytes()).get("CFBundleIdentifier")
                except Exception:
                    pass
            bid = bid or b.stem
            norm_bid = bid.replace("FaceBundleCompanion", "FaceBundle").replace("Companion", "")
            smap = load_strings_dir(b)
            for key_id in {bid, norm_bid, b.stem, b.stem.replace("Companion", "")}:
                dest = bundle_strings.setdefault(key_id, {})
                for k, langs in smap.items():
                    d2 = dest.setdefault(k, {})
                    for l, v in langs.items():
                        d2.setdefault(l, v)

    en_probed = json.loads(en_probed_path.read_text())["descriptions"]
    rev_global: dict[str, list[dict[str, str]]] = {}
    for langs in ntk_strings.values():
        if "en" in langs:
            rev_global.setdefault(langs["en"], []).append(langs)
    for smap in bundle_strings.values():
        for langs in smap.values():
            if "en" in langs:
                rev_global.setdefault(langs["en"], []).append(langs)

    descriptions: dict[str, dict[str, str]] = {}
    for fam in all_fams:
        en_val = en_probed.get(fam)
        found = None
        if en_val and en_val in ntk_strings:
            found = ntk_strings[en_val]
        elif fam.startswith("bundle:"):
            bid = fam[len("bundle:") :]
            b_cands = [bid, bid.split(".")[-1]]
            if en_val:
                for bc in b_cands:
                    if en_val in bundle_strings.get(bc, {}):
                        found = bundle_strings[bc][en_val]
                        break
            if not found and en_val and en_val in rev_global:
                found = max(rev_global[en_val], key=len)
            if not found:
                for bc in b_cands:
                    smap = bundle_strings.get(bc, {})
                    for prio in ("GALLERY_DESCRIPTION", "DETAIL_DESCRIPTION", "_DESCRIPTION"):
                        for k, langs in sorted(smap.items()):
                            ku = k.upper()
                            if (
                                prio in ku
                                and "VO_" not in ku
                                and "EDIT_OPTION" not in ku
                                and "ACCESSIBILITY" not in ku
                                and "TINKER" not in ku
                                and len(langs) >= 4
                            ):
                                found = langs
                                break
                        if found:
                            break
                    if found:
                        break
        else:
            if en_val and en_val in rev_global:
                found = max(rev_global[en_val], key=len)

        if not found or not all(l in found for l in ("en", "ru", "zh", "ko")):
            raise RuntimeError(f"Missing 4-locale description for {fam} (en_probed={en_val!r})")
        descriptions[fam] = {
            l: found[l].replace("\xa0", " ").strip() for l in ("en", "ru", "zh", "ko")
        }

    return {
        "schema": 1,
        "source": "watchOS 26.2 (23S303) & iOS 26.2 (23C54) native face descriptions",
        "descriptions": descriptions,
    }


def resolve_slot_rect(r: dict, width: float, height: float) -> dict:
    """Resolve CALayer-centered contentTransform into exact screen-space normalized bounds."""
    x = float(r["x"])
    y = float(r["y"])
    w = float(r["w"])
    h = float(r["h"])
    tr = r.get("transform")
    if isinstance(tr, list) and len(tr) == 6:
        sx, sy, tx, ty = float(tr[0]), float(tr[3]), float(tr[4]), float(tr[5])
        cx = x + w * 0.5
        cy = y + h * 0.5
        w = w * abs(sx)
        h = h * abs(sy)
        x = cx - w * 0.5 + tx
        y = cy - h * 0.5 + ty
    return {
        "nx": round(x / width, 5),
        "ny": round(y / height, 5),
        "nw": round(w / width, 5),
        "nh": round(h / height, 5),
        "hAlign": int(r.get("hAlign", 1)),
        "vAlign": int(r.get("vAlign", 1)),
        "clips": bool(r.get("clips", False)),
    }


def build_slot_frames(probed_slot_frames_path: Path) -> dict:
    raw = json.loads(probed_slot_frames_path.read_text())
    width = float(raw["width"])
    height = float(raw["height"])
    families_out: dict[str, dict] = {}
    for fam, entry in sorted(raw["families"].items()):
        def_in = entry.get("default") or {}
        def_out = {
            slot: resolve_slot_rect(rect, width, height)
            for slot, rect in sorted(def_in.items())
        }
        fam_obj: dict = {"default": def_out}
        variants_in = entry.get("variants") or {}
        variants_out: dict[str, dict] = {}
        for field, opts in sorted(variants_in.items()):
            opts_out: dict[str, dict] = {}
            for val, rects in sorted(opts.items()):
                if not rects:
                    continue
                resolved = {
                    slot: resolve_slot_rect(rect, width, height)
                    for slot, rect in sorted(rects.items())
                }
                if resolved != def_out:
                    opts_out[val] = resolved
            if opts_out:
                variants_out[field] = opts_out
        if variants_out:
            fam_obj["variants"] = variants_out
        families_out[fam] = fam_obj

    # Add Photos (NTKParmesanFaceBundle) top & bottom inline slot rects (UtilitarianSmallFlat, family 6)
    families_out["bundle:com.apple.NTKParmesanFaceBundle"] = {
        "default": {
            "top": {
                "nx": round(122.0 / width, 5),
                "ny": round(28.0 / height, 5),
                "nw": round(178.0 / width, 5),
                "nh": round(34.0 / height, 5),
                "hAlign": 1,
                "vAlign": 1,
                "clips": True,
            },
            "bottom": {
                "nx": round(122.0 / width, 5),
                "ny": round(446.0 / height, 5),
                "nw": round(178.0 / width, 5),
                "nh": round(34.0 / height, 5),
                "hAlign": 1,
                "vAlign": 1,
                "clips": True,
            },
        }
    }

    return {
        "schema": 1,
        "source": "watchOS 26.2 (23S303) NTKFaceView layout rules",
        "width": int(width),
        "height": int(height),
        "families": families_out,
    }


def encode_png_to_webp(png_path: Path, tmp_webp_dir: Path) -> tuple[Path, bytes]:
    out_webp = tmp_webp_dir / (png_path.stem + ".webp")
    subprocess.run(
        ["cwebp", "-lossless", "-exact", "-m", "4", "-quiet", str(png_path), "-o", str(out_webp)],
        check=True,
    )
    return png_path, out_webp.read_bytes()


def build_builtin_complications(watchos_sprites_dir: Path, ios_sprites_dir: Path) -> tuple[dict, int]:
    w_manifest = json.loads((watchos_sprites_dir / "manifest.json").read_text())
    i_manifest = json.loads((ios_sprites_dir / "manifest.json").read_text())

    # Collect all PNGs referenced by COMPLICATION_SPECS
    needed_pngs: dict[tuple[str, str], Path] = {}
    for spec in COMPLICATION_SPECS:
        sk = spec["spriteKey"]
        if not sk:
            continue
        if sk in w_manifest:
            base = watchos_sprites_dir
            fmap = w_manifest[sk]
        elif sk in i_manifest:
            base = ios_sprites_dir
            fmap = i_manifest[sk]
        else:
            raise RuntimeError(f"Missing rendered sprites for {spec['id']} (spriteKey={sk})")
        for fk, fname in fmap.items():
            needed_pngs[(sk, fk)] = base / fname

    tmp_webp_dir = Path("/tmp/wf_rich/webp_stage")
    if tmp_webp_dir.exists():
        shutil.rmtree(tmp_webp_dir)
    tmp_webp_dir.mkdir(parents=True, exist_ok=True)

    unique_pngs = sorted(set(needed_pngs.values()))
    png_to_hash: dict[Path, str] = {}
    hash_to_bytes: dict[str, bytes] = {}
    with ThreadPoolExecutor(max_workers=8) as pool:
        for png_path, webp_bytes in pool.map(
            lambda p: encode_png_to_webp(p, tmp_webp_dir), unique_pngs
        ):
            digest = hashlib.sha256(webp_bytes).hexdigest()[:24]
            png_to_hash[png_path] = f"{digest}.webp"
            hash_to_bytes[f"{digest}.webp"] = webp_bytes

    # Publish complication_artwork cleanly (no stale orphans!)
    if ARTWORK_DIR.exists():
        shutil.rmtree(ARTWORK_DIR)
    ARTWORK_DIR.mkdir(parents=True, exist_ok=True)
    total_bytes = 0
    for fname, raw_bytes in sorted(hash_to_bytes.items()):
        (ARTWORK_DIR / fname).write_bytes(raw_bytes)
        total_bytes += len(raw_bytes)

    complications_out: list[dict] = []
    for spec in COMPLICATION_SPECS:
        sk = spec["spriteKey"]
        artwork: dict[str, str] = {}
        if sk:
            fmap = w_manifest.get(sk) or i_manifest.get(sk) or {}
            base = watchos_sprites_dir if sk in w_manifest else ios_sprites_dir
            for fk, fname in sorted(fmap.items()):
                artwork[fk] = png_to_hash[base / fname]
        entry = {
            "id": spec["id"],
            "section": spec["section"],
            "sectionTitles": SECTIONS[spec["section"]],
            "labels": spec["labels"],
            "supportedFamilies": spec["supportedFamilies"],
            "pickerEnabled": bool(spec["pickerEnabled"]),
            "matchers": spec["matchers"],
            "artwork": artwork,
        }
        if spec["wire"] is not None:
            entry["wire"] = spec["wire"]
        complications_out.append(entry)

    return (
        {
            "schema": 1,
            "source": "watchOS 26.2 (23S303) & iOS 26.2 (23C54) native complications",
            "sections": SECTIONS,
            "complications": complications_out,
        },
        total_bytes,
    )


def main() -> int:
    out_root = Path("/tmp/wf_rich")
    slot_frames = build_slot_frames(out_root / "out/slot_frames.json")
    descriptions = build_face_descriptions(out_root / "out/face_descriptions.json")
    builtins, artwork_bytes = build_builtin_complications(
        out_root / "sprites_watchos", out_root / "sprites_ios"
    )

    (ASSETS_DIR / "complication_slot_frames_26_2.json").write_text(
        json.dumps(slot_frames, ensure_ascii=False, separators=(",", ":")) + "\n",
        encoding="utf-8",
    )
    (ASSETS_DIR / "face_descriptions_26_2.json").write_text(
        json.dumps(descriptions, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    (ASSETS_DIR / "builtin_complications_26_2.json").write_text(
        json.dumps(builtins, ensure_ascii=False, separators=(",", ":")) + "\n",
        encoding="utf-8",
    )

    artwork_count = len(list(ARTWORK_DIR.glob("*.webp")))
    pickable = sum(1 for c in builtins["complications"] if c["pickerEnabled"])
    print(f"Slot frames: {len(slot_frames['families'])} families written")
    print(f"Face descriptions: {len(descriptions['descriptions'])} families (en/ru/zh/ko) written")
    print(
        f"Builtin complications: {len(builtins['complications'])} entries ({pickable} pickable) "
        f"-> {artwork_count} lossless WebP sprites ({artwork_bytes / 1024:.1f} KiB total)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())

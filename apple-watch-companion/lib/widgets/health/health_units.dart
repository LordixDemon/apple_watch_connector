import 'package:flutter/cupertino.dart';
import '../../theme/ios_colors.dart';

/// Locale-aware physical units and concise UI labels for Health cards across
/// EN, RU, ZH, and KO without altering underlying numeric/HealthKit values.
final class HealthUnits {
  final String kcal;
  final String min;
  final String hr;
  final String sec;
  final String meter;
  final String km;
  final String ml;
  final String mg;
  final String mgDl;
  final String ms;
  final String perMin;
  final String mmHg;
  final String db;
  final String kg;
  final String cm;
  final String watt;
  final String kmh;
  final String mps;
  final String rpm;
  final String met;
  final String maxPrefix;
  final String showLess;
  final String Function(int count) showMore;
  final String localeCode;

  const HealthUnits._({
    required this.localeCode,
    required this.kcal,
    required this.min,
    required this.hr,
    required this.sec,
    required this.meter,
    required this.km,
    required this.ml,
    required this.mg,
    required this.mgDl,
    required this.ms,
    required this.perMin,
    required this.mmHg,
    required this.db,
    required this.kg,
    required this.cm,
    required this.watt,
    required this.kmh,
    required this.mps,
    required this.rpm,
    required this.met,
    required this.maxPrefix,
    required this.showLess,
    required this.showMore,
  });

  static final HealthUnits _en = HealthUnits._(
    localeCode: 'en',
    kcal: 'kcal',
    min: 'min',
    hr: 'hr',
    sec: 's',
    meter: 'm',
    km: 'km',
    ml: 'mL',
    mg: 'mg',
    mgDl: 'mg/dL',
    ms: 'ms',
    perMin: '/min',
    mmHg: 'mmHg',
    db: 'dB',
    kg: 'kg',
    cm: 'cm',
    watt: 'W',
    kmh: 'km/h',
    mps: 'm/s',
    rpm: 'rpm',
    met: 'MET',
    maxPrefix: 'Max',
    showLess: 'Show Less',
    showMore: (n) => 'Show $n More',
  );

  static final HealthUnits _ru = HealthUnits._(
    localeCode: 'ru',
    kcal: 'ккал',
    min: 'мин',
    hr: 'ч',
    sec: 'с',
    meter: 'м',
    km: 'км',
    ml: 'мл',
    mg: 'мг',
    mgDl: 'мг/дл',
    ms: 'мс',
    perMin: '/мин',
    mmHg: 'мм рт. ст.',
    db: 'дБ',
    kg: 'кг',
    cm: 'см',
    watt: 'Вт',
    kmh: 'км/ч',
    mps: 'м/с',
    rpm: 'об/мин',
    met: 'МЕТ',
    maxPrefix: 'Макс.',
    showLess: 'Свернуть',
    showMore: (n) => 'Показать ещё $n',
  );

  static final HealthUnits _zh = HealthUnits._(
    localeCode: 'zh',
    kcal: '千卡',
    min: '分钟',
    hr: '小时',
    sec: '秒',
    meter: '米',
    km: '公里',
    ml: '毫升',
    mg: '毫克',
    mgDl: 'mg/dL',
    ms: '毫秒',
    perMin: '次/分',
    mmHg: 'mmHg',
    db: '分贝',
    kg: '公斤',
    cm: '厘米',
    watt: '瓦',
    kmh: '公里/时',
    mps: '米/秒',
    rpm: '转/分',
    met: 'MET',
    maxPrefix: '最高',
    showLess: '收起',
    showMore: (n) => '展开其余 $n 项',
  );

  static final HealthUnits _ko = HealthUnits._(
    localeCode: 'ko',
    kcal: 'kcal',
    min: '분',
    hr: '시간',
    sec: '초',
    meter: 'm',
    km: 'km',
    ml: 'mL',
    mg: 'mg',
    mgDl: 'mg/dL',
    ms: 'ms',
    perMin: '/분',
    mmHg: 'mmHg',
    db: 'dB',
    kg: 'kg',
    cm: 'cm',
    watt: 'W',
    kmh: 'km/h',
    mps: 'm/s',
    rpm: 'rpm',
    met: 'MET',
    maxPrefix: '최대',
    showLess: '접기',
    showMore: (n) => '$n개 더 보기',
  );

  static HealthUnits of(String localeName) {
    final code = localeName.toLowerCase();
    if (code.startsWith('ru')) return _ru;
    if (code.startsWith('zh')) return _zh;
    if (code.startsWith('ko')) return _ko;
    return _en;
  }

  String formatDurationSeconds(double seconds) {
    final totalSec = seconds.round().clamp(0, 8640000);
    final h = totalSec ~/ 3600;
    final m = (totalSec % 3600) ~/ 60;
    final s = totalSec % 60;
    if (localeCode == 'ru') {
      if (h > 0) return '$h ч ${m.toString().padLeft(2, '0')} мин';
      if (m > 0) return '$m мин ${s.toString().padLeft(2, '0')} с';
      return '$s с';
    }
    if (localeCode == 'zh') {
      if (h > 0) return '$h小时${m.toString().padLeft(2, '0')}分';
      if (m > 0) return '$m分${s.toString().padLeft(2, '0')}秒';
      return '$s秒';
    }
    if (localeCode == 'ko') {
      if (h > 0) return '$h시간 ${m.toString().padLeft(2, '0')}분';
      if (m > 0) return '$m분 ${s.toString().padLeft(2, '0')}초';
      return '$s초';
    }
    if (h > 0) return '${h}h ${m.toString().padLeft(2, '0')}m';
    if (m > 0) return '${m}m ${s.toString().padLeft(2, '0')}s';
    return '${s}s';
  }

  String localizeEcgClassification(int code, String fallback) {
    if (localeCode == 'en') return fallback;
    if (localeCode == 'ru') {
      return switch (code) {
        1 => 'Плохая запись',
        2 => 'Неопределённый результат',
        3 => 'Синусовый ритм',
        4 || 8 || 9 => 'Фибрилляция предсердий',
        5 => 'Пульс выше 120',
        6 => 'Пульс ниже 50',
        7 => 'Высокий пульс',
        10 => 'Пульс выше 150',
        _ => fallback,
      };
    }
    if (localeCode == 'zh') {
      return switch (code) {
        1 => '记录质量不佳',
        2 => '结果不明确',
        3 => '窦性心律',
        4 || 8 || 9 => '房颤',
        5 => '心率高于 120',
        6 => '心率低于 50',
        7 => '心率偏高',
        10 => '心率高于 150',
        _ => fallback,
      };
    }
    if (localeCode == 'ko') {
      return switch (code) {
        1 => '측정 불량',
        2 => '판독 불가',
        3 => '동리듬',
        4 || 8 || 9 => '심방세동',
        5 => '심박수 120 초과',
        6 => '심박수 50 미만',
        7 => '높은 심박수',
        10 => '심박수 150 초과',
        _ => fallback,
      };
    }
    return fallback;
  }

  String formatAge(Duration age) {
    final totalSec = age.inSeconds < 0 ? 0 : age.inSeconds;
    if (totalSec < 10) {
      return switch (localeCode) {
        'ru' => 'Только что',
        'zh' => '刚刚',
        'ko' => '방금',
        _ => 'Just now',
      };
    }
    if (totalSec < 60) {
      return switch (localeCode) {
        'ru' => '$totalSec сек назад',
        'zh' => '$totalSec秒前',
        'ko' => '$totalSec초 전',
        _ => '${totalSec}s ago',
      };
    }
    final totalMin = totalSec ~/ 60;
    if (totalMin < 60) {
      return switch (localeCode) {
        'ru' => '$totalMin мин назад',
        'zh' => '$totalMin分钟前',
        'ko' => '$totalMin분 전',
        _ => '${totalMin}m ago',
      };
    }
    final totalHours = totalMin ~/ 60;
    if (totalHours < 24) {
      return switch (localeCode) {
        'ru' => '$totalHours ч назад',
        'zh' => '$totalHours小时前',
        'ko' => '$totalHours시간 전',
        _ => '${totalHours}h ago',
      };
    }
    final totalDays = totalHours ~/ 24;
    return switch (localeCode) {
      'ru' => '$totalDays дн назад',
      'zh' => '$totalDays天前',
      'ko' => '$totalDays일 전',
      _ => '${totalDays}d ago',
    };
  }

  ({String label, Color color}) heartRateZone(double bpm) {
    if (bpm < 60) {
      return (
        label: switch (localeCode) {
          'ru' => 'Покой',
          'zh' => '静息',
          'ko' => '안정',
          _ => 'Resting',
        },
        color: IosColors.systemTeal,
      );
    }
    if (bpm < 100) {
      return (
        label: switch (localeCode) {
          'ru' => 'Норма',
          'zh' => '正常',
          'ko' => '정상',
          _ => 'Normal',
        },
        color: IosColors.systemGreen,
      );
    }
    if (bpm < 130) {
      return (
        label: switch (localeCode) {
          'ru' => 'Умеренная',
          'zh' => '中等强度',
          'ko' => '보통',
          _ => 'Moderate',
        },
        color: IosColors.systemYellow,
      );
    }
    if (bpm < 155) {
      return (
        label: switch (localeCode) {
          'ru' => 'Кардио',
          'zh' => '有氧',
          'ko' => '유산소',
          _ => 'Cardio',
        },
        color: IosColors.systemOrange,
      );
    }
    return (
      label: switch (localeCode) {
        'ru' => 'Пик',
        'zh' => '峰值',
        'ko' => '최대',
        _ => 'Peak',
      },
      color: IosColors.systemPink,
    );
  }

  String get syncedBadge => switch (localeCode) {
    'ru' => 'СИНХРОНИЗИРОВАНО',
    'zh' => '已同步',
    'ko' => '동기화됨',
    _ => 'SYNCED',
  };

  String get healthSyncRateLimited => switch (localeCode) {
    'ru' => 'Синхронизация уже выполнена недавно — попробуйте через пару секунд.',
    'zh' => '刚刚已同步，请几秒后再试。',
    'ko' => '방금 동기화되었습니다. 잠시 후 다시 시도하세요.',
    _ => 'Recently synced — try again in a few seconds.',
  };

  String get measurePulse => switch (localeCode) {
    'ru' => 'Измерить пульс',
    'zh' => '测量心率',
    'ko' => '심박수 측정',
    _ => 'Measure Heart Rate',
  };

  String get measureShort => switch (localeCode) {
    'ru' => 'Измерить',
    'zh' => '测量',
    'ko' => '측정',
    _ => 'Measure',
  };

  String get stopLive => switch (localeCode) {
    'ru' => 'Остановить',
    'zh' => '停止监测',
    'ko' => '중지',
    _ => 'Stop Live',
  };

  String get wakeWatchSensor => switch (localeCode) {
    'ru' => 'Датчик часов',
    'zh' => '唤醒手表传感器',
    'ko' => '워치 센서 깨우기',
    _ => 'Wake Watch Sensor',
  };

  String get liveMonitoringBadge => switch (localeCode) {
    'ru' => 'В РЕАЛЬНОМ ВРЕМЕНИ',
    'zh' => '实时监测',
    'ko' => '실시간',
    _ => 'LIVE',
  };

  String get waitingForWatchSensor => switch (localeCode) {
    'ru' => 'ОЖИДАНИЕ ДАТЧИКА',
    'zh' => '等待传感器',
    'ko' => '센서 대기 중',
    _ => 'LISTENING',
  };

  String get latestReadingBadge => switch (localeCode) {
    'ru' => 'ПОСЛЕДНЕЕ ИЗМЕРЕНИЕ',
    'zh' => '最近记录',
    'ko' => '최근 측정',
    _ => 'LATEST READING',
  };

  String get watchPpgTip => switch (localeCode) {
    'ru' =>
      'Для непрерывного потока 1 Гц откройте приложение «Пульс» на Apple Watch или нажмите «Датчик часов».',
    'zh' => '在 Apple Watch 上打开“心率”应用或轻点“唤醒手表传感器”以开启连续 1 Hz 光学监测。',
    'ko' =>
      '연속 1 Hz 실시간 측정을 위해 Apple Watch에서 심박수 앱을 열거나 ‘워치 센서 깨우기’를 탭하세요.',
    _ =>
      'Open the Heart Rate app on Apple Watch or tap Wake Watch Sensor for continuous 1 Hz optical readings.',
  };

  String get watchSensorSent => switch (localeCode) {
    'ru' => 'Запрос отправлен на Apple Watch…',
    'zh' => '已向 Apple Watch 发送启动请求…',
    'ko' => 'Apple Watch에 센서 요청을 보냈습니다…',
    _ => 'Wakeup request sent to Apple Watch…',
  };

  String get watchSensorStarted => switch (localeCode) {
    'ru' => 'Датчик на Apple Watch активирован.',
    'zh' => 'Apple Watch 传感器已启动。',
    'ko' => 'Apple Watch 센서가 활성화되었습니다.',
    _ => 'Apple Watch optical sensor activated.',
  };

  String get watchSensorFailed => switch (localeCode) {
    'ru' =>
      'Откройте приложение «Пульс» на часах вручную — экран сразу покажет поток.',
    'zh' => '请在手表上手动打开“心率”应用，屏幕将实时显示心率。',
    'ko' => '워치에서 심박수 앱을 직접 열면 이 화면에 실시간으로 표시됩니다.',
    _ =>
      'Open the Heart Rate app directly on your Watch — readings stream here automatically.',
  };

  String get watchDisconnectedHint => switch (localeCode) {
    'ru' => 'Часы не подключены — показаны сохранённые данные.',
    'zh' => '手表未连接，当前显示已缓存数据。',
    'ko' => '워치가 연결되지 않아 저장된 데이터를 표시합니다.',
    _ => 'Watch offline — showing last synced readings.',
  };

  String get intradayChartTitle => switch (localeCode) {
    'ru' => 'ПУЛЬС ЗА ДЕНЬ',
    'zh' => '今日心率曲线',
    'ko' => '오늘의 심박수',
    _ => 'TODAY’S HEART RATE',
  };

  String get scrubChartHint => switch (localeCode) {
    'ru' => 'Проведите по графику для точного значения',
    'zh' => '拖动图表查看具体时间点心率',
    'ko' => '차트를 드래그하여 시간별 심박수 확인',
    _ => 'Drag chart to inspect readings',
  };

  String get minLabel => switch (localeCode) {
    'ru' => 'Мин',
    'zh' => '最低',
    'ko' => '최저',
    _ => 'Min',
  };

  String get avgLabel => switch (localeCode) {
    'ru' => 'Средн.',
    'zh' => '平均',
    'ko' => '평균',
    _ => 'Avg',
  };

  String get maxLabel => switch (localeCode) {
    'ru' => 'Макс',
    'zh' => '最高',
    'ko' => '최고',
    _ => 'Max',
  };

  String get recentReadingsTitle => switch (localeCode) {
    'ru' => 'ПОСЛЕДНИЕ ИЗМЕРЕНИЯ',
    'zh' => '近期测量记录',
    'ko' => '최근 측정 기록',
    _ => 'RECENT READINGS',
  };

  String get noReadingsYet => switch (localeCode) {
    'ru' =>
      'Измерений пульса пока нет. Нажмите «Измерить пульс» и откройте «Пульс» на часах.',
    'zh' => '暂无心率记录。请点击“测量心率”并在手表上打开心率应用。',
    'ko' => '아직 심박수 기록이 없습니다. ‘심박수 측정’을 누르고 워치에서 심박수 앱을 열어보세요.',
    _ =>
      'No heart rate readings yet. Tap Measure Heart Rate and open Heart Rate on your Watch.',
  };

  String get sevenDayHistoryTitle => switch (localeCode) {
    'ru' => 'ИСТОРИЯ ЗА 7 ДНЕЙ',
    'zh' => '近 7 天记录',
    'ko' => '최근 7일 기록',
    _ => '7-DAY HISTORY',
  };

  String localizeMenstrualFlow(int value) {
    return switch (localeCode) {
      'ru' => switch (value) {
        1 => 'Не указано',
        2 => 'Лёгкие',
        3 => 'Средние',
        4 => 'Обильные',
        5 => 'Нет',
        _ => '#$value',
      },
      'zh' => switch (value) {
        1 => '未指定',
        2 => '少量',
        3 => '中等',
        4 => '大量',
        5 => '无',
        _ => '#$value',
      },
      'ko' => switch (value) {
        1 => '미지정',
        2 => '적음',
        3 => '보통',
        4 => '많음',
        5 => '없음',
        _ => '#$value',
      },
      _ => switch (value) {
        1 => 'Unspecified',
        2 => 'Light',
        3 => 'Medium',
        4 => 'Heavy',
        5 => 'None',
        _ => '#$value',
      },
    };
  }

  String localizeOvulationTest(int value) {
    return switch (localeCode) {
      'ru' => switch (value) {
        1 => 'Отрицат.',
        2 => 'Пик ЛГ',
        3 => 'Неопред.',
        4 => 'Эстроген',
        _ => '#$value',
      },
      'zh' => switch (value) {
        1 => '阴性',
        2 => 'LH 峰值',
        3 => '不确定',
        4 => '雌激素升高',
        _ => '#$value',
      },
      'ko' => switch (value) {
        1 => '음성',
        2 => 'LH 급증',
        3 => '불확실',
        4 => '에스트로겐',
        _ => '#$value',
      },
      _ => switch (value) {
        1 => 'Negative',
        2 => 'LH Surge',
        3 => 'Indeterminate',
        4 => 'Estrogen Surge',
        _ => '#$value',
      },
    };
  }

  String localizeCervicalMucus(int value) {
    return switch (localeCode) {
      'ru' => switch (value) {
        1 => 'Сухо',
        2 => 'Липкая',
        3 => 'Кремовая',
        4 => 'Водянистая',
        5 => 'Яичный белок',
        _ => '#$value',
      },
      'zh' => switch (value) {
        1 => '干燥',
        2 => '黏稠',
        3 => '乳状',
        4 => '水样',
        5 => '蛋清状',
        _ => '#$value',
      },
      'ko' => switch (value) {
        1 => '건조함',
        2 => '끈적임',
        3 => '크림형',
        4 => '묽음',
        5 => '계란 흰자',
        _ => '#$value',
      },
      _ => switch (value) {
        1 => 'Dry',
        2 => 'Sticky',
        3 => 'Creamy',
        4 => 'Watery',
        5 => 'Egg White',
        _ => '#$value',
      },
    };
  }

  String localizeSymptomKey(String key) {
    if (localeCode == 'ru') {
      return switch (key) {
        'Headache' => 'Головная боль',
        'Fatigue' => 'Усталость',
        'Fever' => 'Жар',
        'Coughing' => 'Кашель',
        'Nausea' => 'Тошнота',
        'Dizziness' => 'Головокружение',
        'AbdominalCramps' => 'Спазмы в животе',
        'LowerBackPain' => 'Боль в пояснице',
        'SoreThroat' => 'Боль в горле',
        'RunnyNose' => 'Насморк',
        'SinusCongestion' => 'Заложенность носа',
        'Chills' => 'Озноб',
        'MoodChanges' => 'Смена настроения',
        'SleepChanges' => 'Изменения сна',
        'AppetiteChanges' => 'Изменения аппетита',
        'ShortnessOfBreath' => 'Одышка',
        'ChestTightnessOrPain' => 'Боль в груди',
        'GeneralizedBodyAche' => 'Ломота в теле',
        'LossOfSmell' => 'Потеря обоняния',
        'LossOfTaste' => 'Потеря вкуса',
        'Bloating' => 'Вздутие',
        'HotFlashes' => 'Приливы',
        'NightSweats' => 'Ночная потливость',
        _ => _splitCamelCase(key),
      };
    }
    if (localeCode == 'zh') {
      return switch (key) {
        'Headache' => '头痛',
        'Fatigue' => '疲劳',
        'Fever' => '发热',
        'Coughing' => '咳嗽',
        'Nausea' => '恶心',
        'Dizziness' => '头晕',
        'AbdominalCramps' => '腹痛',
        'LowerBackPain' => '下背痛',
        'SoreThroat' => '喉咙痛',
        'RunnyNose' => '流鼻涕',
        'SinusCongestion' => '鼻塞',
        'Chills' => '发冷',
        'MoodChanges' => '情绪变化',
        'SleepChanges' => '睡眠变化',
        'AppetiteChanges' => '食欲变化',
        'ShortnessOfBreath' => '呼吸急促',
        'ChestTightnessOrPain' => '胸闷胸痛',
        'GeneralizedBodyAche' => '全身酸痛',
        'LossOfSmell' => '嗅觉丧失',
        'LossOfTaste' => '味觉丧失',
        'Bloating' => '腹胀',
        'HotFlashes' => '潮热',
        'NightSweats' => '盗汗',
        _ => _splitCamelCase(key),
      };
    }
    if (localeCode == 'ko') {
      return switch (key) {
        'Headache' => '두통',
        'Fatigue' => '피로',
        'Fever' => '발열',
        'Coughing' => '기침',
        'Nausea' => '메스꺼움',
        'Dizziness' => '어지럼증',
        'AbdominalCramps' => '복통',
        'LowerBackPain' => '요통',
        'SoreThroat' => '인후통',
        'RunnyNose' => '콧물',
        'SinusCongestion' => '코막힘',
        'Chills' => '오한',
        'MoodChanges' => '기분 변화',
        'SleepChanges' => '수면 변화',
        'AppetiteChanges' => '식욕 변화',
        'ShortnessOfBreath' => '호흡 곤란',
        'ChestTightnessOrPain' => '가슴 답답함/통증',
        'GeneralizedBodyAche' => '전신 통증',
        'LossOfSmell' => '후각 상실',
        'LossOfTaste' => '미각 상실',
        'Bloating' => '복부 팽만',
        'HotFlashes' => '안면 홍조',
        'NightSweats' => '야간 발한',
        _ => _splitCamelCase(key),
      };
    }
    return _splitCamelCase(key);
  }

  static String _splitCamelCase(String input) => input
      .replaceAllMapped(RegExp(r'(?<=[a-z])(?=[A-Z])'), (_) => ' ')
      .replaceAllMapped(RegExp(r'(?<=[A-Z])(?=[A-Z][a-z])'), (_) => ' ');

  String localizeWorkoutTitle(int activityType, String fallback) {
    if (localeCode == 'en') return fallback;
    if (localeCode == 'ru') {
      return switch (activityType) {
        13 => 'Велосипед',
        20 => 'Силовая тренировка',
        24 => 'Пеший туризм',
        37 => 'Бег',
        46 => 'Плавание',
        50 => 'Функциональная тренировка',
        52 => 'Ходьба',
        57 => 'Йога',
        63 => 'ВИИТ',
        _ => fallback,
      };
    }
    if (localeCode == 'zh') {
      return switch (activityType) {
        13 => '骑行',
        20 => '力量训练',
        24 => '徒步',
        37 => '跑步',
        46 => '游泳',
        50 => '功能性力量训练',
        52 => '步行',
        57 => '瑜伽',
        63 => '高强度间歇训练',
        _ => fallback,
      };
    }
    if (localeCode == 'ko') {
      return switch (activityType) {
        13 => '사이클링',
        20 => '근력 운동',
        24 => '하이킹',
        37 => '달리기',
        46 => '수영',
        50 => '기능성 근력 운동',
        52 => '걷기',
        57 => '요가',
        63 => '고강도 인터벌 트레이닝',
        _ => fallback,
      };
    }
    return fallback;
  }
}

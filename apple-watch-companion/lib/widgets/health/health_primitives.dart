import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';

/// Locale-aware physical units and concise UI labels for Health cards across
/// EN, RU, ZH, and KO without altering underlying numeric/HealthKit values.
final class HealthUnits {
  final String kcal;
  final String min;
  final String hr;
  final String sec;
  final String meter;
  final String ml;
  final String ms;
  final String perMin;
  final String mmHg;
  final String db;
  final String kg;
  final String cm;
  final String watt;
  final String kmh;
  final String rpm;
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
    required this.ml,
    required this.ms,
    required this.perMin,
    required this.mmHg,
    required this.db,
    required this.kg,
    required this.cm,
    required this.watt,
    required this.kmh,
    required this.rpm,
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
    ml: 'mL',
    ms: 'ms',
    perMin: '/min',
    mmHg: 'mmHg',
    db: 'dB',
    kg: 'kg',
    cm: 'cm',
    watt: 'W',
    kmh: 'km/h',
    rpm: 'rpm',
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
    ml: 'мл',
    ms: 'мс',
    perMin: '/мин',
    mmHg: 'мм рт. ст.',
    db: 'дБ',
    kg: 'кг',
    cm: 'см',
    watt: 'Вт',
    kmh: 'км/ч',
    rpm: 'об/мин',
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
    ml: '毫升',
    ms: '毫秒',
    perMin: '次/分',
    mmHg: 'mmHg',
    db: '分贝',
    kg: '公斤',
    cm: '厘米',
    watt: '瓦',
    kmh: '公里/时',
    rpm: '转/分',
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
    ml: 'mL',
    ms: 'ms',
    perMin: '/분',
    mmHg: 'mmHg',
    db: 'dB',
    kg: 'kg',
    cm: 'cm',
    watt: 'W',
    kmh: 'km/h',
    rpm: 'rpm',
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
    'ru' => 'Откройте приложение «Пульс» на часах вручную — экран сразу покажет поток.',
    'zh' => '请在手表上手动打开“心率”应用，屏幕将实时显示心率。',
    'ko' => '워치에서 심박수 앱을 직접 열면 이 화면에 실시간으로 표시됩니다.',
    _ => 'Open the Heart Rate app directly on your Watch — readings stream here automatically.',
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
    'ru' => 'Измерений пульса пока нет. Нажмите «Измерить пульс» и откройте «Пульс» на часах.',
    'zh' => '暂无心率记录。请点击“测量心率”并在手表上打开心率应用。',
    'ko' => '아직 심박수 기록이 없습니다. ‘심박수 측정’을 누르고 워치에서 심박수 앱을 열어보세요.',
    _ => 'No heart rate readings yet. Tap Measure Heart Rate and open Heart Rate on your Watch.',
  };

  String get sevenDayHistoryTitle => switch (localeCode) {
    'ru' => 'ИСТОРИЯ ЗА 7 ДНЕЙ',
    'zh' => '近 7 天记录',
    'ko' => '최근 7일 기록',
    _ => '7-DAY HISTORY',
  };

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

/// Shared formatting and progress clamping helpers for Health UI cards.
abstract final class HealthFormat {
  static String clock(int epochMs) {
    if (epochMs <= 0) return '—';
    final dt = DateTime.fromMillisecondsSinceEpoch(epochMs).toLocal();
    return '${dt.hour.toString().padLeft(2, '0')}:${dt.minute.toString().padLeft(2, '0')}';
  }

  static String dateTime(int epochMs) {
    final dt = DateTime.fromMillisecondsSinceEpoch(epochMs).toLocal();
    final mo = dt.month.toString().padLeft(2, '0');
    final da = dt.day.toString().padLeft(2, '0');
    final hr = dt.hour.toString().padLeft(2, '0');
    final mn = dt.minute.toString().padLeft(2, '0');
    return '$mo-$da · $hr:$mn';
  }

  static String compactNumber(double value, {int decimals = 1}) {
    if ((value - value.roundToDouble()).abs() < 1e-6) {
      return value.round().toString();
    }
    return value.toStringAsFixed(decimals);
  }

  static double safeProgress(num value, num goal, {double max = 1.0}) {
    if (goal <= 0 || !value.isFinite || !goal.isFinite) return 0.0;
    final ratio = value / goal;
    if (!ratio.isFinite) return 0.0;
    return ratio.clamp(0.0, max).toDouble();
  }

  static String formatMinutes(int minutes, {String? locale}) {
    final code = (locale ?? 'en').toLowerCase();
    final hours = minutes ~/ 60;
    final rem = minutes % 60;
    if (code.startsWith('ru')) {
      if (minutes <= 0) return '0 мин';
      if (hours == 0) return '$rem мин';
      if (rem == 0) return '$hours ч';
      return '$hours ч $rem мин';
    }
    if (code.startsWith('zh')) {
      if (minutes <= 0) return '0分';
      if (hours == 0) return '$rem分';
      if (rem == 0) return '$hours小时';
      return '$hours小时$rem分';
    }
    if (code.startsWith('ko')) {
      if (minutes <= 0) return '0분';
      if (hours == 0) return '$rem분';
      if (rem == 0) return '$hours시간';
      return '$hours시간 $rem분';
    }
    if (minutes <= 0) return '0m';
    if (hours == 0) return '${rem}m';
    if (rem == 0) return '${hours}h';
    return '${hours}h ${rem}m';
  }
}

/// Standard iOS 26.2 rounded Bento dark card container shared across Health sections.
class HealthSectionCard extends StatelessWidget {
  final Widget child;

  const HealthSectionCard({super.key, required this.child});

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.symmetric(
        horizontal: CompanionSpacing.pageInset,
      ),
      child: Container(
        padding: const EdgeInsets.all(18),
        decoration: BoxDecoration(
          color: IosColors.secondaryGroupedBackground,
          borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
          border: Border.all(
            color: IosColors.cardSpecularBorder,
            width: 0.5,
          ),
        ),
        child: child,
      ),
    );
  }
}

/// Uppercase section header typography shared across Health dashboard cards.
class HealthSectionTitle extends StatelessWidget {
  final String text;
  final int? maxLines;

  const HealthSectionTitle(this.text, {super.key, this.maxLines});

  @override
  Widget build(BuildContext context) {
    return Text(
      text,
      style: const TextStyle(
        color: IosColors.secondaryLabel,
        fontSize: 12,
        fontWeight: FontWeight.w700,
        letterSpacing: 0.5,
      ),
      maxLines: maxLines,
      overflow: maxLines == null ? null : TextOverflow.ellipsis,
    );
  }
}

/// Labeled horizontal progress bar used by Sleep stages and legacy Activity rings.
class HealthProgressBar extends StatelessWidget {
  final String title;
  final String valueText;
  final double progress;
  final Color color;

  const HealthProgressBar({
    super.key,
    required this.title,
    required this.valueText,
    required this.progress,
    required this.color,
  });

  @override
  Widget build(BuildContext context) {
    final clamped = progress.isFinite ? progress.clamp(0.0, 1.0) : 0.0;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Expanded(
              child: Text(
                title,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                ),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
            ),
            const SizedBox(width: 8),
            Text(
              valueText,
              style: TextStyle(
                color: color,
                fontSize: 12,
                fontWeight: FontWeight.w700,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
          ],
        ),
        const SizedBox(height: 6),
        ClipRRect(
          borderRadius: BorderRadius.circular(4),
          child: Container(
            height: 7,
            width: double.infinity,
            color: color.withValues(alpha: 0.2),
            alignment: Alignment.centerLeft,
            child: FractionallySizedBox(
              widthFactor: clamped,
              child: Container(color: color),
            ),
          ),
        ),
      ],
    );
  }
}

/// Compact metric card tile used in responsive Health grids (Vitals & Performance).
class HealthMetricTile extends StatelessWidget {
  final IconData icon;
  final Color color;
  final String label;
  final String value;
  final String unit;
  final String? detail;
  final bool accentUnit;

  const HealthMetricTile({
    super.key,
    required this.icon,
    required this.color,
    required this.label,
    required this.value,
    this.unit = '',
    this.detail,
    this.accentUnit = true,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: HealthColors.metricTileBackground,
        borderRadius: BorderRadius.circular(18),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(icon, color: color, size: 15),
              const SizedBox(width: 5),
              Expanded(
                child: Text(
                  label,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 12,
                    fontWeight: FontWeight.w600,
                  ),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          Row(
            crossAxisAlignment: CrossAxisAlignment.baseline,
            textBaseline: TextBaseline.alphabetic,
            children: [
              Flexible(
                child: Text(
                  value,
                  style: TextStyle(
                    color: IosColors.label,
                    fontSize: accentUnit ? 22 : 21,
                    fontWeight: FontWeight.w800,
                    fontFeatures: const [FontFeature.tabularFigures()],
                  ),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
              if (unit.isNotEmpty) ...[
                const SizedBox(width: 4),
                Text(
                  unit,
                  style: TextStyle(
                    color: accentUnit ? color : IosColors.secondaryLabel,
                    fontSize: accentUnit ? 11 : 12,
                    fontWeight: accentUnit ? FontWeight.w700 : FontWeight.w600,
                  ),
                ),
              ],
            ],
          ),
          if (detail != null) ...[
            const SizedBox(height: 2),
            Text(
              detail!,
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 10,
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ],
        ],
      ),
    );
  }
}

/// Responsive 2-column (mobile) / 3-column (desktop) tile grid for Health metrics.
class HealthMetricGrid extends StatelessWidget {
  final List<Widget> children;
  final double minTileWidth;

  const HealthMetricGrid({
    super.key,
    required this.children,
    this.minTileWidth = 0,
  });

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) {
        final maxW = constraints.maxWidth;
        const spacing = 10.0;
        final cols = maxW >= 560
            ? 3
            : (maxW < 230 ? 1 : 2);
        final tileWidth = math.max(
          0.0,
          (maxW - spacing * (cols - 1)) / cols,
        );
        final width = math.min(
          maxW,
          minTileWidth > 0 ? math.max(minTileWidth, tileWidth) : tileWidth,
        );
        return Wrap(
          spacing: spacing,
          runSpacing: spacing,
          children: [
            for (final child in children) SizedBox(width: width, child: child),
          ],
        );
      },
    );
  }
}

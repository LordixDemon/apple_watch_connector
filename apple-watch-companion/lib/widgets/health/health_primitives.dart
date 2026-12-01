import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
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
        1 => 'Синусовый ритм',
        2 => 'Фибрилляция предсердий',
        3 => 'Низкий пульс',
        4 => 'Высокий пульс',
        5 => 'Неопределённый результат',
        6 => 'Плохая запись',
        _ => fallback,
      };
    }
    if (localeCode == 'zh') {
      return switch (code) {
        1 => '窦性心律',
        2 => '房颤',
        3 => '心率偏低',
        4 => '心率偏高',
        5 => '结果不明确',
        6 => '记录质量不佳',
        _ => fallback,
      };
    }
    if (localeCode == 'ko') {
      return switch (code) {
        1 => '동리듬',
        2 => '심방세동',
        3 => '낮은 심박수',
        4 => '높은 심박수',
        5 => '판독 불가',
        6 => '측정 불량',
        _ => fallback,
      };
    }
    return fallback;
  }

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

/// Standard rounded dark card container shared across Health dashboard sections.
class HealthSectionCard extends StatelessWidget {
  final Widget child;

  const HealthSectionCard({super.key, required this.child});

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16),
      child: Container(
        padding: const EdgeInsets.all(18),
        decoration: BoxDecoration(
          color: IosColors.secondaryGroupedBackground,
          borderRadius: BorderRadius.circular(14),
          border: Border.all(
            color: IosColors.separator.withValues(alpha: 0.45),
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
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: HealthColors.metricTileBackground,
        borderRadius: BorderRadius.circular(12),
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

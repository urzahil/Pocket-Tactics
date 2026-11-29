package rocks.urzahil.pockettactics.data

/**
 * The points the rating chart draws: the rating before the first rated attempt, then the rating
 * after each one, thinned to a bounded number of points.
 *
 * @property attempts how many rated attempts the curve covers, before any thinning.
 */
data class RatingCurve(val points: List<Int>, val attempts: Int) {

    companion object {
        val EMPTY = RatingCurve(emptyList(), 0)

        /**
         * Thins [steps] to at most [maxPoints] points (at least 4). Each bucket of consecutive
         * points keeps its lowest and highest rating, in the order they happened, so peaks and
         * dips survive; the first and the latest rating are always kept.
         */
        fun of(steps: List<RatingStep>, maxPoints: Int): RatingCurve {
            if (steps.isEmpty()) return EMPTY
            val all = ArrayList<Int>(steps.size + 1)
            all.add(steps.first().ratingBefore)
            steps.forEach { all.add(it.ratingAfter) }
            return RatingCurve(downsample(all, maxPoints.coerceAtLeast(4)), steps.size)
        }

        internal fun downsample(values: List<Int>, maxPoints: Int): List<Int> {
            if (values.size <= maxPoints) return values
            val inner = values.subList(1, values.size - 1)
            // Two points per bucket, leaving room for the first and last value.
            val buckets = (maxPoints - 2) / 2
            val result = ArrayList<Int>(maxPoints)
            result.add(values.first())
            for (b in 0 until buckets) {
                val from = (b.toLong() * inner.size / buckets).toInt()
                val to = ((b + 1).toLong() * inner.size / buckets).toInt()
                if (from >= to) continue
                var minIdx = from
                var maxIdx = from
                for (i in from until to) {
                    if (inner[i] < inner[minIdx]) minIdx = i
                    if (inner[i] > inner[maxIdx]) maxIdx = i
                }
                if (minIdx == maxIdx) {
                    result.add(inner[minIdx])
                } else {
                    result.add(inner[minOf(minIdx, maxIdx)])
                    result.add(inner[maxOf(minIdx, maxIdx)])
                }
            }
            result.add(values.last())
            return result
        }
    }
}

/**
 * Rate limiting.
 *
 * Two backends:
 *   - Upstash Redis (when UPSTASH_REDIS_REST_URL/TOKEN are set) — a real,
 *     cluster-wide limit that survives cold starts.
 *   - In-memory fallback — per instance only. It is honest about that: the
 *     response carries `X-RateLimit-Scope: instance` so the client and the
 *     operator know the limit is not global.
 */

const memory = new Map();

function windowStart(now, windowMs) {
  return Math.floor(now / windowMs) * windowMs;
}

export function limitPerMinute() {
  const n = Number(process.env.RATE_LIMIT_PER_MIN || 30);
  return Number.isFinite(n) && n > 0 ? n : 30;
}

export function hasRedis() {
  return Boolean(process.env.UPSTASH_REDIS_REST_URL && process.env.UPSTASH_REDIS_REST_TOKEN);
}

/**
 * @returns {Promise<{allowed: boolean, remaining: number, reset: number, scope: 'global'|'instance'}>}
 */
export async function checkRateLimit(key) {
  const limit = limitPerMinute();
  const windowMs = 60_000;
  const now = Date.now();
  const bucket = windowStart(now, windowMs);
  const reset = Math.ceil((bucket + windowMs) / 1000);

  if (hasRedis()) {
    try {
      const redisKey = `jarvis:rl:${key}:${bucket}`;
      const url = `${process.env.UPSTASH_REDIS_REST_URL.replace(/\/$/, '')}/pipeline`;
      const res = await fetch(url, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${process.env.UPSTASH_REDIS_REST_TOKEN}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify([
          ['INCR', redisKey],
          ['EXPIRE', redisKey, '70'],
        ]),
      });
      if (res.ok) {
        const data = await res.json();
        const count = Number(data?.[0]?.result ?? 0);
        return { allowed: count <= limit, remaining: Math.max(0, limit - count), reset, scope: 'global' };
      }
    } catch {
      // Fall through to the in-memory limiter rather than failing the request.
    }
  }

  const entry = memory.get(key);
  if (!entry || entry.bucket !== bucket) {
    memory.set(key, { bucket, count: 1 });
    return { allowed: true, remaining: limit - 1, reset, scope: 'instance' };
  }
  entry.count += 1;
  return { allowed: entry.count <= limit, remaining: Math.max(0, limit - entry.count), reset, scope: 'instance' };
}

/** Test helper. */
export function _resetMemoryLimiter() {
  memory.clear();
}

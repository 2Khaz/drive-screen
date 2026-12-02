// The deadline covers headers and body consumption, including token renewal.
export async function request(input, init, consume, timeoutMs = 20000) {
  const controller = new AbortController();
  const parent = init.signal;
  const abort = () => controller.abort(parent.reason);
  if (parent?.aborted) abort();
  else parent?.addEventListener('abort', abort, { once: true });
  let timedOut = false;
  const timer = setTimeout(() => { timedOut = true; controller.abort(); }, timeoutMs);
  try {
    for (let attempt = 0; attempt < 2; attempt++) {
      try { return await consume(await fetch(input, { ...init, signal: controller.signal })); }
      catch (error) {
        const canRetry = (init.method || 'GET').toUpperCase() === 'GET' && (error.retryable || error instanceof TypeError);
        if (attempt || !canRetry || controller.signal.aborted) throw error;
        await new Promise((resolve, reject) => {
          const done = () => { controller.signal.removeEventListener('abort', cancelled); resolve(); };
          const cancelled = () => { clearTimeout(pause); reject(controller.signal.reason); };
          const pause = setTimeout(done, 250);
          controller.signal.addEventListener('abort', cancelled, { once: true });
        });
      }
    }
  } catch (error) {
    if (parent?.aborted) throw new DOMException('요청이 취소됐습니다.', 'AbortError');
    if (timedOut) {
      const failure = new Error('서버 응답이 지연되고 있습니다. 연결 상태를 확인한 뒤 다시 시도해 주세요.');
      failure.name = 'TimeoutError'; failure.retryable = true; throw failure;
    }
    if (error instanceof TypeError) error.retryable = true;
    throw error;
  } finally { clearTimeout(timer); parent?.removeEventListener('abort', abort); }
}

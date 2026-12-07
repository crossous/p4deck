// @ts-check
// Sends a review to the P4Deck Review panel through the IDE's built-in web server.

/**
 * @param {any} review
 * @param {any} diff
 * @param {{ port?: number, reviewPath?: string, figurePages?: Record<string, string> }} [options]
 */
export async function openInIde(review, diff, options = {}) {
  const port = options.port ?? Number(process.env.P4DECK_PORT || 63342);
  const url = `http://127.0.0.1:${port}/api/p4deck/review`;
  let response;
  try {
    response = await fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ review, diff, source: options.reviewPath ?? null, figurePages: options.figurePages ?? {} }),
    });
  } catch (e) {
    throw new Error(`cannot reach the IDE on port ${port}; is Rider running with P4Deck installed? (${e instanceof Error ? e.message : e})`);
  }
  const text = await response.text();
  if (!response.ok) throw new Error(`the IDE answered ${response.status}: ${text.trim() || response.statusText}`);
  let answer;
  try {
    answer = JSON.parse(text);
  } catch {
    throw new Error(`unexpected answer from the IDE: ${text.trim().slice(0, 200)}`);
  }
  if (!answer.ok) throw new Error(`the IDE could not show the review: ${answer.error ?? "unknown error"}`);
  return String(answer.message ?? "");
}

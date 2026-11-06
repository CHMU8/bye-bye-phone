export function callNative(request: string, callback: (response: string) => void): void {
  fetch('/rpc', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-ByePhone-Preview':'1' }, body: request })
    .then(response => { if(!response.ok) throw new Error('preview unavailable');return response.text() })
    .then(callback).catch(() => callback('{"code":"PREVIEW_SERVER_UNAVAILABLE"}'))
}

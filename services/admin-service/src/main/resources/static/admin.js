(() => {
  const status = document.getElementById('status');
  fetch('/api/v1/admin/control-plane/health', {headers: {'X-Access-Reason': 'provider-control-plane'}})
    .then(response => { if (!response.ok) throw new Error('unavailable'); return response.json(); })
    .then(body => { status.textContent = `Service status: ${body.status}`; })
    .catch(() => { status.textContent = 'Service status unavailable'; });
})();

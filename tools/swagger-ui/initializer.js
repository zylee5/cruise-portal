// Each portal serves this page under its own origin. The page reads the API of that portal only.
const portal = document.currentScript?.dataset.portal === 'passenger' ? 'passenger' : 'staff';

(async () => {
  try {
    const response = await fetch(`/api/v1/${portal}/openapi`, { cache: 'no-store' });
    if (!response.ok) throw new Error('Unable to load API documentation. Refresh this page to try again.');
    const spec = await response.json();
    // The local UI supplies this required server header automatically.
    for (const path of Object.values(spec.paths)) {
      for (const operation of Object.values(path)) {
        for (const parameter of operation.parameters ?? []) {
          if (parameter.in === 'header' && parameter.name === 'X-CSRF-TOKEN') {
            parameter.required = false;
            parameter.description = 'Supplied automatically by the local documentation page.';
          }
        }
      }
    }
    window.ui = window.SwaggerUIBundle({
      spec,
      dom_id: '#swagger-ui',
      deepLinking: true,
      defaultModelsExpandDepth: -1,
      validatorUrl: null,
      persistAuthorization: false,
      withCredentials: true,
      requestInterceptor: async request => {
        const target = new URL(request.url, window.location.origin);
        if (target.origin !== window.location.origin || !target.pathname.startsWith(`/api/v1/${portal}/`)) {
          throw new Error(`Only same-origin ${portal} API requests are supported.`);
        }
        request.credentials = 'same-origin';
        if (!['GET', 'HEAD', 'OPTIONS'].includes(request.method.toUpperCase())) {
          const response = await fetch(`/api/v1/${portal}/auth/csrf`, { cache: 'no-store', credentials: 'same-origin' });
          if (!response.ok) throw new Error('Unable to obtain CSRF state. Try again later.');
          const { token } = await response.json();
          request.headers['X-CSRF-TOKEN'] = token;
        }
        return request;
      },
    });
  } catch (error) {
    const feedback = document.getElementById('docs-error');
    feedback.hidden = false;
    feedback.textContent = error.message;
  }
})();

export function errorHandler(error, req, res, next) {
  // Client errors (bad JSON, body too large, validation, duplicates) keep their status and message.
  // Server errors hide the details unless the error was created to be shown (expose: true).
  const status = error.statusCode || error.status || 500;
  const show = status < 500 || error.expose === true;
  if (status >= 500) console.error(error);
  if (res.headersSent) return next(error);
  res.status(status).json({
    success: false,
    ...(show && typeof error.code === 'string' ? { code: error.code } : {}),
    message: show ? error.message : 'Internal server error. Please contact support.'
  });
}

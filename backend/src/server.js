import express from 'express';
import path from 'node:path';
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';
import cors from 'cors';
import dotenv from 'dotenv';
import cabinetRoutes from './routes/cabinetRoutes.js';
import { errorHandler } from './middleware/errorHandler.js';
import { getPool, closePool } from './config/db.js';

dotenv.config();
const app = express();
app.disable('x-powered-by');
app.use(cors({ origin: process.env.CLIENT_ORIGIN || 'http://localhost:5173' }));
app.use(express.json({ limit: '20kb' }));

app.get('/api/health', async (req, res) => {
  try {
    const pool = await getPool();
    await pool.request().query('SELECT 1');
    res.json({ success: true, api: 'online', database: 'connected' });
  } catch (error) {
    console.error('Health check failed:', error.message);
    res.status(503).json({ success: false, api: 'online', database: 'disconnected' });
  }
});
app.use('/api/cabinet-scans', cabinetRoutes);
app.use('/api', (req, res) => res.status(404).json({ success: false, message: 'Not found.' }));

// Serve the built web app (frontend/dist) so the server PC and the Android app need only one address.
const distDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../frontend/dist');
if (fs.existsSync(distDir)) {
  app.use(express.static(distDir));
  app.get('*', (req, res) => res.sendFile(path.join(distDir, 'index.html')));
}
app.use(errorHandler);

const port = Number(process.env.PORT || 5000);
const server = app.listen(port, '0.0.0.0', () => console.log(`Cabinet Validation API running on port ${port}`));

function shutdown() {
  server.close(() => closePool().finally(() => process.exit(0)));
  setTimeout(() => process.exit(1), 10000).unref();
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);

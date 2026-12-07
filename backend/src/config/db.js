import sql from 'mssql';
import dotenv from 'dotenv';
dotenv.config();

const config = {
  user: process.env.DB_USER,
  password: process.env.DB_PASSWORD,
  server: process.env.DB_SERVER || 'localhost',
  database: process.env.DB_DATABASE || 'CabinetValidation',
  port: Number(process.env.DB_PORT || 1433),
  options: {
    encrypt: process.env.DB_ENCRYPT === 'true',
    trustServerCertificate: process.env.DB_TRUST_SERVER_CERTIFICATE === 'true'
  },
  pool: { max: 10, min: 0, idleTimeoutMillis: 30000 }
};

let poolPromise = null;

// Returns a shared, connected pool. A failed connection attempt is not cached,
// so the next request tries again instead of failing until the server restarts.
export function getPool() {
  if (!poolPromise) {
    const pool = new sql.ConnectionPool(config);
    pool.on('error', (error) => {
      console.error('SQL pool error:', error);
      if (poolPromise) {
        poolPromise = null;
        pool.close().catch(() => {});
      }
    });
    poolPromise = pool.connect().catch((error) => {
      poolPromise = null;
      throw error;
    });
  }
  return poolPromise;
}

export async function closePool() {
  const pending = poolPromise;
  poolPromise = null;
  if (pending) await pending.then((pool) => pool.close()).catch(() => {});
}

export { sql };

// Only public router metadata. Never serialize connection tokens or backup contents.
export function accountRouters(db, accountId, onlineSeconds) {
  const now = Date.now();
  return db.prepare(`
    SELECT r.id,r.name,r.serial,r.tunnel_ip,r.enrolled_at,r.last_seen,r.latency_ms,r.backup_checked_at,
           m.cpu,m.mem_free_kb,m.mem_total_kb
    FROM routers r LEFT JOIN metrics m ON m.id=(
      SELECT id FROM metrics WHERE router_id=r.id ORDER BY id DESC LIMIT 1
    ) WHERE r.account_id=? ORDER BY r.id
  `).all(accountId).map(r => ({
    ...r, online: !!r.last_seen && now - Date.parse(r.last_seen) < onlineSeconds * 1000,
    archives: db.prepare(`SELECT kind,count(*) AS copies,sum(stored_size) AS bytes,max(created_at) AS latest
      FROM router_backups WHERE router_id=? GROUP BY kind ORDER BY kind`).all(r.id),
  }));
}

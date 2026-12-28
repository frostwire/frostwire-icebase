<?php
// Test clock for application calls only. Cookie serialization still uses wall time.
function time(): int {
    return (int) file_get_contents(getenv('ICEBASE_CLOCK_FILE'));
}

function gmdate(string $format, ?int $timestamp = null): string {
    return (new DateTimeImmutable('@' . ($timestamp ?? time())))->format($format);
}

// One serial HTTP worker. Keep live state outside the application's data directory.
final class Redis {
    private SQLite3 $db;

    function connect($host, $port, $timeout) {
        $this->db = new SQLite3(dirname(getenv('ICEBASE_CLOCK_FILE')) . '/live.db');
        $this->db->enableExceptions(true);
        $this->db->exec('CREATE TABLE IF NOT EXISTS scores(k, member, score, PRIMARY KEY(k,member));
                         CREATE TABLE IF NOT EXISTS leases(k PRIMARY KEY, expires)');
        return true;
    }

    private function run($sql, ...$args) {
        $query = $this->db->prepare($sql);
        foreach ($args as $i => $value) {
            $query->bindValue($i + 1, $value, is_int($value) ? SQLITE3_INTEGER : SQLITE3_TEXT);
        }
        return $query->execute();
    }

    function zAdd($key, $score, $member) {
        $this->run('INSERT OR REPLACE INTO scores VALUES(?,?,?)', $key, $member, $score);
    }

    function zRemRangeByScore($key, $min, $max) {
        if ($min !== '-inf') throw new LogicException();
        $this->run('DELETE FROM scores WHERE k=? AND score<=?', $key, (int)$max);
    }

    function zCount($key, $min, $max) {
        if ($max !== '+inf') throw new LogicException();
        return $this->run('SELECT COUNT(*) FROM scores WHERE k=? AND score>=?', $key, (int)$min)
            ->fetchArray(SQLITE3_NUM)[0];
    }

    function set($key, $value, $options) {
        if (!in_array('nx', $options, true)) throw new LogicException();
        $this->run('DELETE FROM leases WHERE expires<=?', time());
        $this->run('INSERT OR IGNORE INTO leases VALUES(?,?)', $key, time() + $options['ex']);
        return $this->db->changes() === 1;
    }

    function close() {
        $this->db->close();
    }
}

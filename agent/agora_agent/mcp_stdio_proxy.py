"""Relays Codex's MCP stdio to the per-turn canvas MCP socket served by the agent daemon."""
import socket, sys, threading


def relay(source, sink):
    try:
        while chunk := source(65536):
            sink(chunk)
    except OSError:
        pass


def main(path):
    connection = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    connection.connect(path)
    stdout = sys.stdout.buffer

    def to_stdout(chunk):
        stdout.write(chunk)
        stdout.flush()

    outbound = threading.Thread(target=relay, args=(connection.recv, to_stdout), daemon=True)
    outbound.start()
    relay(sys.stdin.buffer.read1, connection.sendall)
    try:
        connection.shutdown(socket.SHUT_WR)
    except OSError:
        pass
    outbound.join()


if __name__ == "__main__":
    main(sys.argv[1])

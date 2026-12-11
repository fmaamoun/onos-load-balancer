from scenarios.network import run


def main():
    controller = {
        "name": "c0",
        "ip": "127.0.0.1",
        "port": 6653,
    }

    switch = {
        "name": "s1",
        "dpid": "0000000000000004",
        "protocols": "OpenFlow13",
    }

    subnet = "10.0.3.0/24"

    clients = [
        {"name": "c1", "ip": "10.0.3.1", "bw": 100},
        {"name": "c2", "ip": "10.0.3.90", "bw": 100},
    ]

    backends = [
        {"name": "b1", "ip": "10.0.3.2", "bw": 100},
        {"name": "b2", "ip": "10.0.3.3", "bw": 100},
    ]

    run(
        controller=controller,
        switch=switch,
        subnet=subnet,
        clients=clients,
        backends=backends,
    )


if __name__ == "__main__":
    main()

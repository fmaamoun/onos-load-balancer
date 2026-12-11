from scenarios.network import run


def main():
    controller = {
        "name": "c0",
        "ip": "127.0.0.1",
        "port": 6653,
    }

    switch = {
        "name": "s1",
        "dpid": "0000000000000003",
        "protocols": "OpenFlow13",
    }

    subnet = "10.0.2.0/24"

    clients = [
        {"name": "c1", "ip": "10.0.2.1", "bw": 300},
    ]

    backends = [
        {"name": "b1", "ip": "10.0.2.2", "bw": 100},
        {"name": "b2", "ip": "10.0.2.3", "bw": 100},
        {"name": "b3", "ip": "10.0.2.4", "bw": 100},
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

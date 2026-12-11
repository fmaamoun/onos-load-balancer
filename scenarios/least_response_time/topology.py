from scenarios.network import run


def main():
    run(__file__, [
        {"bw": 100, "delay": "3ms"},
        {"bw": 100, "delay": "15ms"},
        {"bw": 100, "delay": "50ms"},
    ], client_bw=300)


if __name__ == "__main__":
    main()

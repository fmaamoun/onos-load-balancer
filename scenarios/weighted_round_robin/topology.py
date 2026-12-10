from scenarios.network import run


def main():
    run(__file__, [{"bw": 150}, {"bw": 100}, {"bw": 50}])


if __name__ == "__main__":
    main()

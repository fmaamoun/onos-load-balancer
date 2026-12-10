from scenarios.network import run


def main():
    run(__file__, [{"bw": 100}, {"bw": 100}], second_client=True)


if __name__ == "__main__":
    main()

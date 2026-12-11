from scenarios.network import run


def main():
    # Equal backend link bandwidth; WRR weights model relative server capacity.
    run(__file__, [{"bw": 100}, {"bw": 100}, {"bw": 100}])


if __name__ == "__main__":
    main()

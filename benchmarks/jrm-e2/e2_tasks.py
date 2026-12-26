from jpyrust import task


@task("ECHO")
def echo(data, args):
    return data


@task("DOUBLE")
def double(x, args):
    return x * 2

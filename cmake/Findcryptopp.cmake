# Find Crypto++ (cryptopp) without requiring Conan.
#
# Provides:
#   cryptopp_FOUND
#   cryptopp_INCLUDE_DIRS
#   cryptopp_LIBRARIES
#
# Set cryptopp_ROOT to a prefix containing include/cryptopp/*.h and lib/.

find_path(cryptopp_INCLUDE_DIR
    NAMES cryptopp/aes.h
    HINTS ${cryptopp_ROOT} $ENV{cryptopp_ROOT}
    PATH_SUFFIXES include
)

find_library(cryptopp_LIBRARY
    NAMES cryptopp crypto++ cryptopp-static libcryptopp
    HINTS ${cryptopp_ROOT} $ENV{cryptopp_ROOT}
    PATH_SUFFIXES lib lib64
)

include(FindPackageHandleStandardArgs)
find_package_handle_standard_args(cryptopp
    DEFAULT_MSG
    cryptopp_INCLUDE_DIR
    cryptopp_LIBRARY
)

set(cryptopp_INCLUDE_DIRS ${cryptopp_INCLUDE_DIR})
set(cryptopp_LIBRARIES ${cryptopp_LIBRARY})

mark_as_advanced(cryptopp_INCLUDE_DIR cryptopp_LIBRARY)

#pragma once
#include <system_error>
#include <exception>
#include <thread>

// The calling worker and one helper own disjoint output ranges.
template<class Function>
void twoRanges(int count, const Function& work) {
    int middle = count / 2;
    std::thread helper;
    std::exception_ptr workerError;
    try {
        helper = std::thread([&] {
            try { work(middle, count); }
            catch (...) { workerError=std::current_exception(); }
        });
    } catch (const std::system_error&) {
        work(0, count);
        return;
    }
    try { work(0, middle); }
    catch (...) { helper.join(); throw; }
    helper.join();
    if(workerError)std::rethrow_exception(workerError);
}
